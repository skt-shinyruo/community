package com.nowcoder.community.im.realtime.fanout;

import com.nowcoder.community.im.common.command.RoomFanoutCommand;
import com.nowcoder.community.im.common.event.RoomMessagePersistedEvent;
import com.nowcoder.community.im.realtime.presence.RoomPresenceDirectory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

@Service
public class RoomFanoutOwnerService {

    private final RoomPresenceDirectory roomPresenceDirectory;
    private final RoomFanoutDispatcher dispatcher;
    private final RoomFanoutMetrics metrics;

    public RoomFanoutOwnerService(
            RoomPresenceDirectory roomPresenceDirectory,
            RoomFanoutDispatcher dispatcher,
            RoomFanoutMetrics metrics
    ) {
        this.roomPresenceDirectory = roomPresenceDirectory;
        this.dispatcher = dispatcher;
        this.metrics = metrics;
    }

    public void routeAndDispatch(RoomMessagePersistedEvent event) {
        if (event == null || event.roomId() == null || event.seq() <= 0) {
            return;
        }
        List<String> workerIds;
        try {
            workerIds = roomPresenceDirectory.activeWorkerIds(event.roomId()).stream()
                    .filter(StringUtils::hasText)
                    .map(String::trim)
                    .distinct()
                    .toList();
        } catch (RuntimeException failure) {
            metrics.routeFailed();
            throw failure;
        }
        if (workerIds.isEmpty()) {
            metrics.emptyTargetSet();
            return;
        }
        metrics.routesPlanned(workerIds.size());
        List<CompletableFuture<Void>> attempts = new ArrayList<>(workerIds.size());
        for (String workerId : workerIds) {
            RoomFanoutCommand command = new RoomFanoutCommand(
                    workerId,
                    event.roomId(),
                    event.seq(),
                    event.eventId(),
                    event.createdAtEpochMs()
            );
            try {
                CompletableFuture<Void> attempt = dispatcher.dispatch(command);
                attempts.add(attempt == null
                        ? CompletableFuture.failedFuture(new IllegalStateException("room fanout dispatcher returned null"))
                        : attempt);
            } catch (RuntimeException failure) {
                attempts.add(CompletableFuture.failedFuture(failure));
            }
        }
        CompletableFuture.allOf(attempts.toArray(CompletableFuture[]::new))
                .handle((ignored, failure) -> null)
                .join();
        RuntimeException firstFailure = null;
        for (CompletableFuture<Void> attempt : attempts) {
            try {
                attempt.join();
                metrics.commandSent();
            } catch (CompletionException | CancellationException failure) {
                metrics.routeFailed();
                if (firstFailure == null) {
                    firstFailure = asRuntimeFailure(failure);
                }
            }
        }
        if (firstFailure != null) {
            throw new IllegalStateException(
                    "room fanout routed dispatch failed: roomId=" + event.roomId() + ", seq=" + event.seq(),
                    firstFailure
            );
        }
    }

    private static RuntimeException asRuntimeFailure(Throwable failure) {
        Throwable current = failure;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        if (current instanceof RuntimeException runtime) {
            return runtime;
        }
        if (current instanceof Error error) {
            throw error;
        }
        return new IllegalStateException(current);
    }

}
