package com.nowcoder.community.common.outbox;

import com.nowcoder.community.common.logging.EventLogMdcScope;
import com.nowcoder.community.common.logging.EventLogMessage;
import com.nowcoder.community.common.trace.OtelTraceContext;
import com.nowcoder.community.common.trace.TraceContextSnapshot;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.trace.SpanKind;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pull-based outbox worker: claims due events and dispatches to topic handlers.
 *
 * <p>Designed for at-least-once delivery (handlers must be idempotent).</p>
 */
public class OutboxWorker implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(OutboxWorker.class);
    private static final String CATEGORY_ASYNC = "async";
    private static final String LEASE_LOST_METRIC = "outbox.lease.lost";
    private static final String UNHANDLED_TOPIC = "unhandled";
    private static final String TRANSITION_SUCCESS = "success";
    private static final String TRANSITION_RETRY = "retry";
    private static final String TRANSITION_DEAD = "dead";
    private static final String TRANSITION_REFRESH = "refresh";
    private static final String TRANSITION_HEARTBEAT = "heartbeat";
    private static final AtomicInteger HEARTBEAT_THREAD_SEQUENCE = new AtomicInteger();

    private final JdbcOutboxEventStore store;
    private final Map<String, OutboxHandler> handlers;
    private final OutboxProperties properties;
    private final Clock clock;
    private final MeterRegistry meterRegistry;
    private final ScheduledExecutorService heartbeatExecutor;

    public OutboxWorker(
            JdbcOutboxEventStore store,
            Map<String, OutboxHandler> handlers,
            OutboxProperties properties,
            Clock clock
    ) {
        this(store, handlers, properties, clock, null);
    }

    public OutboxWorker(
            JdbcOutboxEventStore store,
            Map<String, OutboxHandler> handlers,
            OutboxProperties properties,
            Clock clock,
            MeterRegistry meterRegistry
    ) {
        if (store == null) {
            throw new IllegalArgumentException("store is required");
        }
        this.store = store;
        this.handlers = immutableHandlerSnapshot(handlers);
        this.properties = properties == null ? new OutboxProperties() : properties;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.meterRegistry = meterRegistry;
        this.heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(
                    task,
                    "outbox-lease-heartbeat-" + HEARTBEAT_THREAD_SEQUENCE.incrementAndGet()
            );
            thread.setDaemon(true);
            return thread;
        });
    }

    public int pollOnce() {
        if (!properties.isEnabled()) {
            return 0;
        }

        Instant pollTime = clock.instant();

        // best-effort recovery for stuck leases
        try {
            int recovered = recoverExpiredLeases(pollTime);
            if (recovered > 0) {
                warnEvent(
                        "outbox_lease_recovery",
                        "degraded",
                        null,
                        "community.reason_code", "expired_leases_recovered",
                        "community.recovered_count", recovered
                );
            }
        } catch (RuntimeException e) {
            warnEvent(
                    "outbox_lease_recovery",
                    "failure",
                    e,
                    "community.reason_code", "recover_failed"
            );
        }

        List<OutboxEvent> due = store.findDuePending(properties.getBatchSize(), pollTime);
        if (due == null || due.isEmpty()) {
            return 0;
        }
        long validCandidates = due.stream()
                .filter(candidate -> candidate != null && candidate.id() != null)
                .count();
        if (validCandidates > 1L) {
            return processBatch(due);
        }
        int processed = 0;

        for (OutboxEvent candidate : due) {
            if (candidate == null || candidate.id() == null) {
                continue;
            }

            Instant claimTime = clock.instant();
            Instant leaseUntil = claimTime.plus(effectiveProcessingLease());
            OutboxLease lease = store.tryClaimProcessing(candidate.id(), leaseUntil, claimTime).orElse(null);
            if (lease == null) {
                continue;
            }

            processed++;
            OutboxEvent event = store.findClaimedEvent(lease).orElse(null);
            if (event == null) {
                recordLeaseLost(candidate, TRANSITION_REFRESH);
                continue;
            }

            TraceContextSnapshot snapshot = TraceContextSnapshot.fromStored(event.traceId(), event.traceparent());
            try (var ignored = OtelTraceContext.openForInbound(
                    snapshot.traceparent(),
                    "outbox.process " + event.topic(),
                    SpanKind.CONSUMER
            )) {
                OutboxHandler handler = handlers.get(event.topic());
                if (handler == null) {
                    handleMissingHandler(event, lease, clock.instant());
                    continue;
                }

                RuntimeException failure = null;
                LeaseHeartbeat heartbeat = startHeartbeat(event, lease);
                boolean leaseOwned;
                try {
                    handler.handle(event);
                } catch (RuntimeException e) {
                    failure = e;
                } finally {
                    leaseOwned = heartbeat.stopAndCheckOwnership();
                }

                if (!leaseOwned) {
                    recordLeaseLost(event, TRANSITION_HEARTBEAT);
                    continue;
                }

                if (failure != null) {
                    handleFailure(event, lease, clock.instant(), failure);
                    continue;
                }

                if (!store.markSucceeded(lease, clock.instant())) {
                    recordLeaseLost(event, TRANSITION_SUCCESS);
                    continue;
                }
            }
        }

        return processed;
    }

    private int processBatch(List<OutboxEvent> due) {
        List<UUID> candidateIds = due.stream()
                .filter(candidate -> candidate != null && candidate.id() != null)
                .map(OutboxEvent::id)
                .toList();
        if (candidateIds.isEmpty()) {
            return 0;
        }
        Instant claimTime = clock.instant();
        Instant leaseUntil = claimTime.plus(effectiveProcessingLease());
        List<JdbcOutboxEventStore.ClaimedOutboxEvent> claimed =
                store.claimDueBatch(candidateIds, leaseUntil, claimTime);
        if (claimed == null || claimed.isEmpty()) {
            return 0;
        }
        int processed = claimed.size();
        List<PendingDispatch> pending = new ArrayList<>();
        for (JdbcOutboxEventStore.ClaimedOutboxEvent row : claimed) {
            if (row == null || row.event() == null || row.lease() == null) {
                continue;
            }
            OutboxEvent event = row.event();
            OutboxLease lease = row.lease();
            OutboxHandler handler = handlers.get(event.topic());
            if (handler == null) {
                handleMissingHandler(event, lease, clock.instant());
                continue;
            }
            LeaseHeartbeat heartbeat = startHeartbeat(event, lease);
            CompletableFuture<Void> future = invokeAsyncHandler(event, handler);
            pending.add(new PendingDispatch(event, lease, heartbeat, future));
        }
        if (pending.isEmpty()) {
            return processed;
        }
        CompletableFuture<?>[] futures = pending.stream()
                .map(PendingDispatch::future)
                .toArray(CompletableFuture[]::new);
        CompletableFuture.allOf(futures).handle((ignored, failure) -> null).join();
        List<OutboxLease> succeeded = new ArrayList<>();
        Map<OutboxLease, OutboxEvent> succeededEvents = new LinkedHashMap<>();
        for (PendingDispatch dispatch : pending) {
            boolean leaseOwned = dispatch.heartbeat().stopAndCheckOwnership();
            if (!leaseOwned) {
                recordLeaseLost(dispatch.event(), TRANSITION_HEARTBEAT);
                continue;
            }
            Throwable failure = failureOf(dispatch.future());
            if (failure != null) {
                handleAsyncFailure(dispatch.event(), dispatch.lease(), failure);
                continue;
            }
            succeeded.add(dispatch.lease());
            succeededEvents.put(dispatch.lease(), dispatch.event());
        }
        if (!succeeded.isEmpty()) {
            List<OutboxLease> lost = store.markSucceededBatch(succeeded, clock.instant());
            if (lost != null) {
                for (OutboxLease lease : lost) {
                    OutboxEvent event = succeededEvents.get(lease);
                    if (event != null) {
                        recordLeaseLost(event, TRANSITION_SUCCESS);
                    }
                }
            }
        }
        return processed;
    }

    private CompletableFuture<Void> invokeAsyncHandler(OutboxEvent event, OutboxHandler handler) {
        TraceContextSnapshot snapshot = TraceContextSnapshot.fromStored(event.traceId(), event.traceparent());
        try (var ignored = OtelTraceContext.openForInbound(
                snapshot.traceparent(),
                "outbox.process " + event.topic(),
                SpanKind.CONSUMER
        )) {
            CompletableFuture<Void> future = handler.handleAsync(event);
            return future == null
                    ? CompletableFuture.failedFuture(new IllegalStateException("outbox handler returned null future"))
                    : future;
        } catch (RuntimeException error) {
            return CompletableFuture.failedFuture(error);
        }
    }

    private static Throwable failureOf(CompletableFuture<Void> future) {
        if (future == null) {
            return new IllegalStateException("outbox handler future is missing");
        }
        try {
            future.join();
            return null;
        } catch (CompletionException error) {
            Throwable cause = error.getCause() == null ? error : error.getCause();
            while (cause instanceof CompletionException && cause.getCause() != null) {
                cause = cause.getCause();
            }
            return cause;
        } catch (RuntimeException error) {
            return error;
        }
    }

    private void handleAsyncFailure(OutboxEvent event, OutboxLease lease, Throwable failure) {
        RuntimeException error = failure instanceof RuntimeException runtime
                ? runtime
                : new IllegalStateException(failure);
        TraceContextSnapshot snapshot = TraceContextSnapshot.fromStored(event.traceId(), event.traceparent());
        try (var ignored = OtelTraceContext.openForInbound(
                snapshot.traceparent(),
                "outbox.process " + event.topic(),
                SpanKind.CONSUMER
        )) {
            handleFailure(event, lease, clock.instant(), error);
        }
    }

    private int recoverExpiredLeases(Instant now) {
        int limit = properties.getRecoverLimit();
        if (limit == OutboxProperties.DEFAULT_RECOVER_LIMIT) {
            // Preserve the original method as a stable seam for existing embedders while
            // its implementation now applies the same bounded default.
            return store.recoverExpiredLeases(now);
        }
        return store.recoverExpiredLeases(now, limit);
    }

    private LeaseHeartbeat startHeartbeat(OutboxEvent event, OutboxLease lease) {
        Duration leaseDuration = effectiveProcessingLease();
        long intervalMillis = heartbeatIntervalMillis(leaseDuration);
        LeaseHeartbeat heartbeat = new LeaseHeartbeat(event, lease, leaseDuration);
        ScheduledFuture<?> future = heartbeatExecutor.scheduleWithFixedDelay(
                heartbeat::renew,
                intervalMillis,
                intervalMillis,
                TimeUnit.MILLISECONDS
        );
        heartbeat.attach(future);
        return heartbeat;
    }

    private Duration effectiveProcessingLease() {
        Duration configured = properties.getProcessingLease();
        if (configured == null || configured.isZero() || configured.isNegative()) {
            return Duration.ofSeconds(30);
        }
        return configured;
    }

    private static long heartbeatIntervalMillis(Duration leaseDuration) {
        long leaseMillis;
        try {
            leaseMillis = leaseDuration.toMillis();
        } catch (ArithmeticException overflow) {
            leaseMillis = Long.MAX_VALUE;
        }
        return Math.max(1L, leaseMillis / 3L);
    }

    private void handleMissingHandler(OutboxEvent event, OutboxLease lease, Instant now) {
        int nextAttemptNumber = Math.max(0, event.retryCount()) + 1;
        String error = "no handler for topic=" + event.topic();
        if (nextAttemptNumber > properties.getMaxRetries()) {
            if (!store.markDead(lease, now, error)) {
                recordLeaseLost(event, TRANSITION_DEAD);
                return;
            }
            warnEvent(
                    "outbox_dispatch",
                    "dead",
                    null,
                    "community.reason_code", "no_handler",
                    "community.event_id", event.eventId(),
                    "community.topic", event.topic(),
                    "community.retry_count", nextAttemptNumber
            );
            return;
        }

        Instant nextRetryAt = now.plus(Duration.ofSeconds(10));
        if (!store.markFailedAndScheduleRetry(lease, now, nextRetryAt, error)) {
            recordLeaseLost(event, TRANSITION_RETRY);
            return;
        }
        warnEvent(
                "outbox_dispatch",
                "degraded",
                null,
                "community.reason_code", "no_handler",
                "community.event_id", event.eventId(),
                "community.topic", event.topic(),
                "community.retry_count", nextAttemptNumber,
                "community.next_retry_at", nextRetryAt
        );
    }

    private void handleFailure(OutboxEvent event, OutboxLease lease, Instant now, RuntimeException error) {
        if (error instanceof OutboxTerminalException terminal) {
            if (!store.markDeadAndScrubPayload(lease, now, terminal.toString())) {
                recordLeaseLost(event, TRANSITION_DEAD, error.getClass().getName());
                return;
            }
            warnEvent(
                    "outbox_dispatch",
                    "dead",
                    null,
                    "community.reason_code", terminal.reasonCode(),
                    "community.event_id", event.eventId(),
                    "community.topic", event.topic(),
                    "community.retry_count", event.retryCount(),
                    "community.error_class", error.getClass().getName(),
                    "community.error_message", error.getMessage()
            );
            return;
        }

        int currentRetryCount = Math.max(0, event.retryCount());
        int nextAttemptNumber = currentRetryCount + 1;
        if (nextAttemptNumber > properties.getMaxRetries()) {
            if (!store.markDead(lease, now, error.toString())) {
                recordLeaseLost(event, TRANSITION_DEAD, error.getClass().getName());
                return;
            }
            warnEvent(
                    "outbox_dispatch",
                    "dead",
                    null,
                    "community.event_id", event.eventId(),
                    "community.topic", event.topic(),
                    "community.retry_count", nextAttemptNumber,
                    "community.error_class", error.getClass().getName(),
                    "community.error_message", error.getMessage()
            );
            return;
        }

        Duration delay = backoffDelay(currentRetryCount, properties.getBaseBackoff(), properties.getMaxBackoff());
        Instant nextRetryAt = now.plus(delay);
        if (!store.markFailedAndScheduleRetry(lease, now, nextRetryAt, error.toString())) {
            recordLeaseLost(event, TRANSITION_RETRY, error.getClass().getName());
            return;
        }
        warnEvent(
                "outbox_dispatch",
                "retry",
                null,
                "community.event_id", event.eventId(),
                "community.topic", event.topic(),
                "community.retry_count", nextAttemptNumber,
                "community.next_retry_at", nextRetryAt,
                "community.error_class", error.getClass().getName(),
                "community.error_message", error.getMessage()
        );
    }

    private void recordLeaseLost(OutboxEvent event, String transition) {
        recordLeaseLost(event, transition, null);
    }

    private void recordLeaseLost(OutboxEvent event, String transition, String errorClass) {
        int retryCount = leaseLostRetryCount(event, transition);
        if (errorClass == null) {
            warnEvent(
                    "outbox_lease_lost",
                    "degraded",
                    null,
                    "community.event_id", event.eventId(),
                    "community.topic", event.topic(),
                    "community.transition", transition,
                    "community.retry_count", retryCount
            );
        } else {
            warnEvent(
                    "outbox_lease_lost",
                    "degraded",
                    null,
                    "community.event_id", event.eventId(),
                    "community.topic", event.topic(),
                    "community.transition", transition,
                    "community.retry_count", retryCount,
                    "community.error_class", errorClass
            );
        }

        if (meterRegistry != null) {
            meterRegistry.counter(
                    LEASE_LOST_METRIC,
                    "topic", metricTopic(event.topic()),
                    "transition", transition
            ).increment();
        }
    }

    private int leaseLostRetryCount(OutboxEvent event, String transition) {
        int currentRetryCount = Math.max(0, event.retryCount());
        if (TRANSITION_SUCCESS.equals(transition) || currentRetryCount == Integer.MAX_VALUE) {
            return currentRetryCount;
        }
        return currentRetryCount + 1;
    }

    private String metricTopic(String eventTopic) {
        return handlers.containsKey(eventTopic) ? eventTopic : UNHANDLED_TOPIC;
    }

    private static Map<String, OutboxHandler> immutableHandlerSnapshot(Map<String, OutboxHandler> handlers) {
        if (handlers == null || handlers.isEmpty()) {
            return Map.of();
        }
        Map<String, OutboxHandler> snapshot = new HashMap<>();
        handlers.forEach((topic, handler) -> {
            if (topic != null && handler != null) {
                snapshot.put(topic, handler);
            }
        });
        return Map.copyOf(snapshot);
    }

    static Duration backoffDelay(int currentRetryCount, Duration base, Duration max) {
        Duration safeBase = base == null ? Duration.ofSeconds(5) : base;
        Duration safeMax = max == null ? Duration.ofMinutes(10) : max;

        int exp = Math.max(0, Math.min(20, currentRetryCount));
        long multiplier = 1L << exp;
        Duration candidate;
        try {
            candidate = safeBase.multipliedBy(multiplier);
        } catch (ArithmeticException ex) {
            candidate = safeMax;
        }
        if (candidate.compareTo(safeMax) > 0) {
            return safeMax;
        }
        return candidate;
    }

    @Override
    public void close() {
        heartbeatExecutor.shutdownNow();
    }

    private record PendingDispatch(
            OutboxEvent event,
            OutboxLease lease,
            LeaseHeartbeat heartbeat,
            CompletableFuture<Void> future
    ) {
    }

    private final class LeaseHeartbeat {

        private final OutboxEvent event;
        private final OutboxLease lease;
        private final Duration leaseDuration;
        private ScheduledFuture<?> future;
        private boolean stopped;
        private boolean leaseOwned = true;

        private LeaseHeartbeat(OutboxEvent event, OutboxLease lease, Duration leaseDuration) {
            this.event = event;
            this.lease = lease;
            this.leaseDuration = leaseDuration;
        }

        private synchronized void attach(ScheduledFuture<?> future) {
            this.future = future;
            if (stopped) {
                future.cancel(false);
            }
        }

        private synchronized void renew() {
            if (stopped || !leaseOwned) {
                return;
            }
            Instant now = clock.instant();
            try {
                leaseOwned = store.renewLease(lease, now, now.plus(leaseDuration));
            } catch (RuntimeException error) {
                warnEvent(
                        "outbox_lease_renewal",
                        "failure",
                        error,
                        "community.event_id", event.eventId(),
                        "community.topic", event.topic(),
                        "community.reason_code", "renew_failed"
                );
            }
        }

        private boolean stopAndCheckOwnership() {
            ScheduledFuture<?> scheduled;
            synchronized (this) {
                stopped = true;
                scheduled = future;
            }
            if (scheduled != null) {
                scheduled.cancel(false);
            }
            synchronized (this) {
                return leaseOwned;
            }
        }
    }

    private void warnEvent(String action, String outcome, Throwable throwable, Object... keyValues) {
        if (keyValues.length % 2 != 0) {
            throw new IllegalArgumentException("Outbox event keyValues must contain key/value pairs");
        }
        try (var ignored = EventLogMdcScope.open(CATEGORY_ASYNC, action, outcome)) {
            String message = EventLogMessage.format(keyValues);
            if (throwable == null) {
                log.warn(message);
            } else {
                log.warn(message, throwable);
            }
        }
    }
}
