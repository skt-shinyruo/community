package com.nowcoder.community.common.outbox;

import com.nowcoder.community.common.id.BinaryUuidCodec;
import com.nowcoder.community.common.id.UuidV7Generator;
import com.nowcoder.community.common.trace.TraceContextSnapshot;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.util.StringUtils;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * JDBC-based outbox store (SSOT=DB table {@code outbox_event}).
 */
public class JdbcOutboxEventStore {

    private final JdbcTemplate jdbcTemplate;
    private final UuidV7Generator idGenerator;

    public JdbcOutboxEventStore(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, new UuidV7Generator());
    }

    public JdbcOutboxEventStore(JdbcTemplate jdbcTemplate, UuidV7Generator idGenerator) {
        if (jdbcTemplate == null) {
            throw new IllegalArgumentException("jdbcTemplate is required");
        }
        if (idGenerator == null) {
            throw new IllegalArgumentException("idGenerator is required");
        }
        this.jdbcTemplate = jdbcTemplate;
        this.idGenerator = idGenerator;
    }

    public boolean enqueue(String eventId, String topic, String eventKey, String payload) {
        OutboxEventDraft draft = new OutboxEventDraft(eventId, topic, eventKey, payload);
        String eid = normalize(draft.eventId(), "eventId");
        String t = normalize(draft.topic(), "topic");
        String k = normalize(draft.eventKey(), "eventKey");
        String p = draft.payload() == null ? "" : draft.payload();
        UUID id = idGenerator.next();
        TraceContextSnapshot trace = TraceContextSnapshot.currentOrNew();

        try {
            jdbcTemplate.update(
                    "insert into outbox_event(id, event_id, topic, event_key, payload, status, lease_token, " +
                            "processing_lease_until, retry_count, next_retry_at, last_error, trace_id, traceparent) " +
                            "values (?, ?, ?, ?, ?, ?, null, null, 0, null, null, ?, ?)",
                    BinaryUuidCodec.toBytes(id),
                    eid,
                    t,
                    k,
                    p,
                    OutboxEventStatus.PENDING,
                    trace.traceId(),
                    trace.traceparent()
            );
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    /**
     * Enqueues a batch of new outbox rows in one JDBC batch. Duplicate event ids are
     * rejected by the database and fail the caller transaction instead of being silently dropped.
     */
    public int enqueueBatch(List<OutboxEventDraft> drafts) {
        if (drafts == null || drafts.isEmpty()) {
            return 0;
        }
        TraceContextSnapshot trace = TraceContextSnapshot.currentOrNew();
        List<Object[]> rows = new java.util.ArrayList<>(drafts.size());
        for (OutboxEventDraft draft : drafts) {
            if (draft == null) {
                continue;
            }
            String eventId = normalize(draft.eventId(), "eventId");
            String topic = normalize(draft.topic(), "topic");
            String eventKey = normalize(draft.eventKey(), "eventKey");
            String payload = draft.payload() == null ? "" : draft.payload();
            rows.add(new Object[]{
                    BinaryUuidCodec.toBytes(idGenerator.next()),
                    eventId,
                    topic,
                    eventKey,
                    payload,
                    OutboxEventStatus.PENDING,
                    trace.traceId(),
                    trace.traceparent()
            });
        }
        if (rows.isEmpty()) {
            return 0;
        }
        jdbcTemplate.batchUpdate(
                "insert into outbox_event(id, event_id, topic, event_key, payload, status, lease_token, " +
                        "processing_lease_until, retry_count, next_retry_at, last_error, trace_id, traceparent) " +
                        "values (?, ?, ?, ?, ?, ?, null, null, 0, null, null, ?, ?)",
                rows
        );
        return rows.size();
    }

    public record OutboxEventDraft(String eventId, String topic, String eventKey, String payload) {
    }

    public record ClaimedOutboxEvent(OutboxEvent event, OutboxLease lease) {
    }

    /**
     * Re-enqueue a previously exhausted event without weakening event-id idempotency.
     */
    public boolean requeueDeadByEventId(String eventId, Instant now) {
        String eid = normalize(eventId, "eventId");
        Timestamp nowTs = Timestamp.from(now == null ? Instant.now() : now);
        int updated = jdbcTemplate.update(
                "update outbox_event set status = ?, lease_token = null, processing_lease_until = null, " +
                        "retry_count = 0, next_retry_at = ?, last_error = null, updated_at = ? " +
                        "where event_id = ? and status = ?",
                OutboxEventStatus.PENDING,
                nowTs,
                nowTs,
                eid,
                OutboxEventStatus.DEAD
        );
        return updated == 1;
    }

    public List<OutboxEvent> findDuePending(int limit, Instant now) {
        int safeLimit = Math.min(500, Math.max(1, limit));
        Timestamp ts = Timestamp.from(now == null ? Instant.now() : now);
        return jdbcTemplate.query(
                "select id, event_id, topic, event_key, payload, status, retry_count, next_retry_at, last_error, trace_id, traceparent " +
                        "from outbox_event " +
                        "where status = ? and (next_retry_at is null or next_retry_at <= ?) " +
                        "order by id asc " +
                        "limit ?",
                rowMapper(),
                OutboxEventStatus.PENDING,
                ts,
                safeLimit
        );
    }

    public Optional<OutboxLease> tryClaimProcessing(UUID id, Instant leaseUntil, Instant now) {
        if (id == null) {
            return Optional.empty();
        }
        UUID token = idGenerator.next();
        Timestamp leaseTs = Timestamp.from(leaseUntil == null ? Instant.now().plusSeconds(30) : leaseUntil);
        Timestamp nowTs = Timestamp.from(now == null ? Instant.now() : now);
        int updated = jdbcTemplate.update(
                "update outbox_event set status = ?, lease_token = ?, processing_lease_until = ?, " +
                        "next_retry_at = null, updated_at = ? where id = ? and status = ? " +
                        "and (next_retry_at is null or next_retry_at <= ?)",
                OutboxEventStatus.PROCESSING,
                BinaryUuidCodec.toBytes(token),
                leaseTs,
                nowTs,
                BinaryUuidCodec.toBytes(id),
                OutboxEventStatus.PENDING,
                nowTs
        );
        return updated == 1 ? Optional.of(new OutboxLease(id, token)) : Optional.empty();
    }

    /**
     * Reload the row after claiming so dispatch never relies on a stale poll snapshot.
     */
    public Optional<OutboxEvent> findClaimedEvent(OutboxLease lease) {
        if (lease == null) {
            return Optional.empty();
        }
        List<OutboxEvent> rows = jdbcTemplate.query(
                "select id, event_id, topic, event_key, payload, status, retry_count, next_retry_at, " +
                        "last_error, trace_id, traceparent from outbox_event " +
                        "where id = ? and status = ? and lease_token = ?",
                rowMapper(),
                BinaryUuidCodec.toBytes(lease.rowId()),
                OutboxEventStatus.PROCESSING,
                BinaryUuidCodec.toBytes(lease.token())
        );
        return rows.stream().findFirst();
    }

    /**
     * Claims due rows with one JDBC batch and reloads the freshly claimed snapshots
     * in a single query. Rows won by another worker are omitted from the result.
     */
    public List<ClaimedOutboxEvent> claimDueBatch(List<UUID> candidateIds, Instant leaseUntil, Instant now) {
        if (candidateIds == null || candidateIds.isEmpty()) {
            return List.of();
        }
        Timestamp leaseTs = Timestamp.from(leaseUntil == null ? Instant.now().plusSeconds(30) : leaseUntil);
        Timestamp nowTs = Timestamp.from(now == null ? Instant.now() : now);
        List<PendingClaim> pending = new ArrayList<>(candidateIds.size());
        List<Object[]> updates = new ArrayList<>(candidateIds.size());
        for (UUID id : candidateIds) {
            if (id == null) {
                continue;
            }
            UUID token = idGenerator.next();
            pending.add(new PendingClaim(id, token));
            updates.add(new Object[]{
                    OutboxEventStatus.PROCESSING,
                    BinaryUuidCodec.toBytes(token),
                    leaseTs,
                    nowTs,
                    BinaryUuidCodec.toBytes(id),
                    OutboxEventStatus.PENDING,
                    nowTs
            });
        }
        if (updates.isEmpty()) {
            return List.of();
        }
        jdbcTemplate.batchUpdate(
                "update outbox_event set status = ?, lease_token = ?, processing_lease_until = ?, " +
                        "next_retry_at = null, updated_at = ? where id = ? and status = ? " +
                        "and (next_retry_at is null or next_retry_at <= ?)",
                updates
        );
        Map<UUID, OutboxEvent> eventsByToken = new HashMap<>();
        List<Object> queryArgs = new ArrayList<>(pending.size() + 1);
        queryArgs.add(OutboxEventStatus.PROCESSING);
        StringBuilder placeholders = new StringBuilder();
        for (int i = 0; i < pending.size(); i++) {
            if (i > 0) {
                placeholders.append(',');
            }
            placeholders.append('?');
            queryArgs.add(BinaryUuidCodec.toBytes(pending.get(i).token()));
        }
        jdbcTemplate.query(
                "select lease_token, id, event_id, topic, event_key, payload, status, retry_count, " +
                        "next_retry_at, last_error, trace_id, traceparent from outbox_event " +
                        "where status = ? and lease_token in (" + placeholders + ")",
                rs -> {
                    UUID token = BinaryUuidCodec.fromBytes(rs.getBytes("lease_token"));
                    if (token != null) {
                        eventsByToken.put(token, mapRow(rs));
                    }
                },
                queryArgs.toArray()
        );
        List<ClaimedOutboxEvent> claimed = new ArrayList<>(pending.size());
        for (PendingClaim claim : pending) {
            OutboxEvent event = eventsByToken.get(claim.token());
            if (event != null) {
                claimed.add(new ClaimedOutboxEvent(event, new OutboxLease(claim.rowId(), claim.token())));
            }
        }
        return claimed;
    }

    /**
     * Extends an active lease while preserving token fencing.
     *
     * <p>An expired lease cannot be resurrected: once the deadline is reached, only the
     * recovery path may move the row back to {@code PENDING}.</p>
     */
    public boolean renewLease(OutboxLease lease, Instant now, Instant leaseUntil) {
        if (lease == null || now == null || leaseUntil == null || !leaseUntil.isAfter(now)) {
            return false;
        }
        Timestamp nowTs = Timestamp.from(now);
        Timestamp leaseTs = Timestamp.from(leaseUntil);
        int updated = jdbcTemplate.update(
                "update outbox_event set processing_lease_until = ?, updated_at = ? " +
                        "where id = ? and status = ? and lease_token = ? " +
                        "and processing_lease_until > ? and processing_lease_until < ?",
                leaseTs,
                nowTs,
                BinaryUuidCodec.toBytes(lease.rowId()),
                OutboxEventStatus.PROCESSING,
                BinaryUuidCodec.toBytes(lease.token()),
                nowTs,
                leaseTs
        );
        return updated == 1;
    }

    public boolean markSucceeded(OutboxLease lease, Instant now) {
        if (lease == null) {
            return false;
        }
        Timestamp nowTs = Timestamp.from(now == null ? Instant.now() : now);
        int updated = jdbcTemplate.update(
                "update outbox_event set status = ?, payload = '', lease_token = null, processing_lease_until = null, " +
                        "next_retry_at = null, last_error = null, updated_at = ? " +
                        "where id = ? and status = ? and lease_token = ? " +
                        "and processing_lease_until > ?",
                OutboxEventStatus.SUCCEEDED,
                nowTs,
                BinaryUuidCodec.toBytes(lease.rowId()),
                OutboxEventStatus.PROCESSING,
                BinaryUuidCodec.toBytes(lease.token()),
                nowTs
        );
        return updated == 1;
    }

    /**
     * Marks all fenced leases successful in one JDBC batch and returns the leases
     * that were not acknowledged (typically because they expired or changed owner).
     */
    public List<OutboxLease> markSucceededBatch(List<OutboxLease> leases, Instant now) {
        if (leases == null || leases.isEmpty()) {
            return List.of();
        }
        Timestamp nowTs = Timestamp.from(now == null ? Instant.now() : now);
        List<OutboxLease> candidates = new ArrayList<>(leases.size());
        List<Object[]> updates = new ArrayList<>(leases.size());
        for (OutboxLease lease : leases) {
            if (lease == null || lease.rowId() == null || lease.token() == null) {
                continue;
            }
            candidates.add(lease);
            updates.add(new Object[]{
                    OutboxEventStatus.SUCCEEDED,
                    nowTs,
                    BinaryUuidCodec.toBytes(lease.rowId()),
                    OutboxEventStatus.PROCESSING,
                    BinaryUuidCodec.toBytes(lease.token()),
                    nowTs
            });
        }
        if (updates.isEmpty()) {
            return List.of();
        }
        int[] counts = jdbcTemplate.batchUpdate(
                "update outbox_event set status = ?, payload = '', lease_token = null, processing_lease_until = null, " +
                        "next_retry_at = null, last_error = null, updated_at = ? " +
                        "where id = ? and status = ? and lease_token = ? and processing_lease_until > ?",
                updates
        );
        List<OutboxLease> lost = new ArrayList<>();
        List<OutboxLease> uncertain = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            int count = counts != null && i < counts.length ? counts[i] : Statement.SUCCESS_NO_INFO;
            if (count == 0 || count == Statement.EXECUTE_FAILED) {
                lost.add(candidates.get(i));
            } else if (count != 1) {
                uncertain.add(candidates.get(i));
            }
        }
        if (!uncertain.isEmpty()) {
            List<Object> queryArgs = new ArrayList<>(uncertain.size() + 1);
            queryArgs.add(OutboxEventStatus.PROCESSING);
            StringBuilder placeholders = new StringBuilder();
            for (int i = 0; i < uncertain.size(); i++) {
                if (i > 0) {
                    placeholders.append(',');
                }
                placeholders.append('?');
                queryArgs.add(BinaryUuidCodec.toBytes(uncertain.get(i).token()));
            }
            Set<UUID> stillHeld = new HashSet<>();
            jdbcTemplate.query(
                    "select lease_token from outbox_event where status = ? and lease_token in (" + placeholders + ")",
                    rs -> {
                        UUID token = BinaryUuidCodec.fromBytes(rs.getBytes("lease_token"));
                        if (token != null) {
                            stillHeld.add(token);
                        }
                    },
                    queryArgs.toArray()
            );
            for (OutboxLease lease : uncertain) {
                if (stillHeld.contains(lease.token())) {
                    lost.add(lease);
                }
            }
        }
        return lost;
    }

    public boolean markDead(OutboxLease lease, Instant now, String lastError) {
        if (lease == null) {
            return false;
        }
        Timestamp nowTs = Timestamp.from(now == null ? Instant.now() : now);
        int updated = jdbcTemplate.update(
                "update outbox_event set status = ?, lease_token = null, processing_lease_until = null, " +
                        "next_retry_at = null, last_error = ?, updated_at = ? " +
                        "where id = ? and status = ? and lease_token = ? " +
                        "and processing_lease_until > ?",
                OutboxEventStatus.DEAD,
                truncateError(lastError),
                nowTs,
                BinaryUuidCodec.toBytes(lease.rowId()),
                OutboxEventStatus.PROCESSING,
                BinaryUuidCodec.toBytes(lease.token()),
                nowTs
        );
        return updated == 1;
    }

    /**
     * Moves an intentionally discarded event to its terminal state and erases its payload.
     */
    public boolean markDeadAndScrubPayload(OutboxLease lease, Instant now, String lastError) {
        if (lease == null) {
            return false;
        }
        Timestamp nowTs = Timestamp.from(now == null ? Instant.now() : now);
        int updated = jdbcTemplate.update(
                "update outbox_event set status = ?, payload = '', lease_token = null, processing_lease_until = null, " +
                        "next_retry_at = null, last_error = ?, updated_at = ? " +
                        "where id = ? and status = ? and lease_token = ? " +
                        "and processing_lease_until > ?",
                OutboxEventStatus.DEAD,
                truncateError(lastError),
                nowTs,
                BinaryUuidCodec.toBytes(lease.rowId()),
                OutboxEventStatus.PROCESSING,
                BinaryUuidCodec.toBytes(lease.token()),
                nowTs
        );
        return updated == 1;
    }

    public boolean markFailedAndScheduleRetry(OutboxLease lease, Instant now, Instant nextRetryAt, String lastError) {
        if (lease == null) {
            return false;
        }
        Timestamp nowTs = Timestamp.from(now == null ? Instant.now() : now);
        Timestamp nextTs = Timestamp.from(nextRetryAt == null ? nowTs.toInstant().plusSeconds(5) : nextRetryAt);
        int updated = jdbcTemplate.update(
                "update outbox_event set status = ?, lease_token = null, processing_lease_until = null, " +
                        "retry_count = retry_count + 1, next_retry_at = ?, last_error = ?, updated_at = ? " +
                        "where id = ? and status = ? and lease_token = ? " +
                        "and processing_lease_until > ?",
                OutboxEventStatus.PENDING,
                nextTs,
                truncateError(lastError),
                nowTs,
                BinaryUuidCodec.toBytes(lease.rowId()),
                OutboxEventStatus.PROCESSING,
                BinaryUuidCodec.toBytes(lease.token()),
                nowTs
        );
        return updated == 1;
    }

    /**
     * Recover events stuck in PROCESSING whose lease has expired.
     */
    public int recoverExpiredLeases(Instant now) {
        return recoverExpiredLeases(now, OutboxProperties.DEFAULT_RECOVER_LIMIT);
    }

    /**
     * Recovers at most {@code limit} expired leases. Each transition is fenced by the
     * lease token and deadline observed during the bounded scan, so a concurrent renewal
     * wins without being overwritten by a stale recovery candidate.
     */
    public int recoverExpiredLeases(Instant now, int limit) {
        int safeLimit = Math.min(500, Math.max(0, limit));
        if (safeLimit == 0) {
            return 0;
        }
        Timestamp nowTs = Timestamp.from(now == null ? Instant.now() : now);
        List<ExpiredLeaseCandidate> candidates = jdbcTemplate.query(
                "select id, lease_token, processing_lease_until from outbox_event " +
                        "where status = ? and processing_lease_until is not null " +
                        "and processing_lease_until <= ? " +
                        "order by processing_lease_until asc, id asc limit ?",
                (rs, rowNum) -> new ExpiredLeaseCandidate(
                        BinaryUuidCodec.fromBytes(rs.getBytes("id")),
                        BinaryUuidCodec.fromBytes(rs.getBytes("lease_token")),
                        rs.getTimestamp("processing_lease_until")
                ),
                OutboxEventStatus.PROCESSING,
                nowTs,
                safeLimit
        );

        int recovered = 0;
        for (ExpiredLeaseCandidate candidate : candidates) {
            int updated = jdbcTemplate.update(
                    "update outbox_event set status = ?, lease_token = null, processing_lease_until = null, " +
                            "next_retry_at = ?, updated_at = ? where id = ? and status = ? " +
                            "and processing_lease_until = ? " +
                            "and (lease_token = ? or (lease_token is null and ? is null))",
                    OutboxEventStatus.PENDING,
                    nowTs,
                    nowTs,
                    BinaryUuidCodec.toBytes(candidate.rowId()),
                    OutboxEventStatus.PROCESSING,
                    candidate.deadline(),
                    BinaryUuidCodec.toBytes(candidate.token()),
                    BinaryUuidCodec.toBytes(candidate.token())
            );
            recovered += updated;
        }
        return recovered;
    }

    public List<OutboxBacklogRow> countBacklogByTopicAndStatus() {
        return jdbcTemplate.query(
                "select topic, status, count(*) as row_count from outbox_event " +
                        "where status in (?, ?, ?) group by topic, status order by topic asc, status asc",
                (rs, rowNum) -> new OutboxBacklogRow(
                        rs.getString("topic"),
                        rs.getString("status"),
                        rs.getLong("row_count")
                ),
                OutboxEventStatus.PENDING,
                OutboxEventStatus.PROCESSING,
                OutboxEventStatus.DEAD
        );
    }

    public boolean requeueDeadForReplay(UUID id, Instant now, String reason) {
        if (id == null) {
            return false;
        }
        Timestamp nowTs = Timestamp.from(now == null ? Instant.now() : now);
        int updated = jdbcTemplate.update(
                "update outbox_event set status = ?, lease_token = null, processing_lease_until = null, " +
                        "retry_count = 0, next_retry_at = ?, last_error = ?, updated_at = ? where id = ? and status = ?",
                OutboxEventStatus.PENDING,
                nowTs,
                truncateError("replay requested: " + (StringUtils.hasText(reason) ? reason.trim() : "manual")),
                nowTs,
                BinaryUuidCodec.toBytes(id),
                OutboxEventStatus.DEAD
        );
        return updated == 1;
    }

    private static String normalize(String value, String name) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value.trim();
    }

    private static String truncateError(String err) {
        if (err == null) {
            return null;
        }
        String s = err.trim();
        if (s.length() <= 255) {
            return s;
        }
        return s.substring(0, 255);
    }

    private static RowMapper<OutboxEvent> rowMapper() {
        return (rs, rowNum) -> mapRow(rs);
    }

    private static OutboxEvent mapRow(ResultSet rs) throws SQLException {
        Timestamp nextRetryAt = rs.getTimestamp("next_retry_at");
        return new OutboxEvent(
                BinaryUuidCodec.fromBytes(rs.getBytes("id")),
                rs.getString("event_id"),
                rs.getString("topic"),
                rs.getString("event_key"),
                rs.getString("payload"),
                rs.getString("status"),
                rs.getInt("retry_count"),
                nextRetryAt == null ? null : nextRetryAt.toInstant(),
                rs.getString("last_error"),
                rs.getString("trace_id"),
                rs.getString("traceparent")
        );
    }

    private record ExpiredLeaseCandidate(UUID rowId, UUID token, Timestamp deadline) {
    }

    private record PendingClaim(UUID rowId, UUID token) {
    }
}
