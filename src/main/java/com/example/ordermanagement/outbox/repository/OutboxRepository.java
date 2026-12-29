package com.example.ordermanagement.outbox.repository;

import com.example.ordermanagement.outbox.entity.OutboxEventRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public class OutboxRepository {

    private final JdbcTemplate jdbcTemplate;

    public OutboxRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void saveNewEvent(UUID id, UUID aggregateId, String eventType, String payloadJson, Instant createdAt) {
        Timestamp ts = Timestamp.from(createdAt);
        jdbcTemplate.update("""
                INSERT INTO outbox_events (id, aggregate_id, event_type, payload, status, retry_count, next_attempt_at, created_at)
                VALUES (?, ?, ?, CAST(? AS jsonb), 'PENDING', 0, ?, ?)
                """, id, aggregateId, eventType, payloadJson, ts, ts);
    }

    public List<OutboxEventRecord> claimBatch(int batchSize, Duration leaseDuration) {
        long leaseMs = leaseDuration.toMillis();
        return jdbcTemplate.query("""
                WITH due AS (
                    SELECT id
                    FROM outbox_events
                    WHERE (status = 'PENDING' AND next_attempt_at <= NOW())
                       OR (status = 'PROCESSING' AND claimed_until <= NOW())
                    ORDER BY created_at
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE outbox_events o
                SET status = 'PROCESSING',
                    claimed_until = NOW() + (? * INTERVAL '1 millisecond')
                FROM due
                WHERE o.id = due.id
                RETURNING o.id, o.aggregate_id, o.event_type, o.payload::text, o.retry_count, o.created_at
                """, (rs, rowNum) -> new OutboxEventRecord(
                rs.getObject("id", UUID.class),
                rs.getObject("aggregate_id", UUID.class),
                rs.getString("event_type"),
                rs.getString("payload"),
                rs.getInt("retry_count"),
                rs.getTimestamp("created_at").toInstant()
        ), batchSize, leaseMs);
    }

    public void markPublished(UUID id) {
        jdbcTemplate.update("""
                UPDATE outbox_events
                SET status = 'PUBLISHED',
                    published_at = NOW(),
                    claimed_until = NULL,
                    last_error = NULL
                WHERE id = ?
                """, id);
    }

    public void markRetryOrFailed(UUID id, int currentRetryCount, int maxRetries, Duration backoff, String error) {
        int nextRetry = currentRetryCount + 1;
        String truncatedError = error != null && error.length() > 1000 ? error.substring(0, 1000) : error;
        if (nextRetry >= maxRetries) {
            jdbcTemplate.update("""
                    UPDATE outbox_events
                    SET status = 'FAILED',
                        retry_count = ?,
                        claimed_until = NULL,
                        last_error = ?
                    WHERE id = ?
                    """, nextRetry, truncatedError, id);
        } else {
            jdbcTemplate.update("""
                    UPDATE outbox_events
                    SET status = 'PENDING',
                        retry_count = ?,
                        next_attempt_at = NOW() + (? * INTERVAL '1 millisecond'),
                        claimed_until = NULL,
                        last_error = ?
                    WHERE id = ?
                    """, nextRetry, backoff.toMillis(), truncatedError, id);
        }
    }

    public long countByStatus(String status) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE status = ?", Long.class, status);
        return count != null ? count : 0L;
    }
}
