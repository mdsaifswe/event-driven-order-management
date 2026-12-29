package com.example.ordermanagement.messaging.consumer;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public class ProcessedEventRepository {

    private final JdbcTemplate jdbcTemplate;

    public ProcessedEventRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean markProcessedIfAbsent(UUID eventId, String eventType) {
        int inserted = jdbcTemplate.update("""
                INSERT INTO processed_events (event_id, event_type, processed_at)
                VALUES (?, ?, NOW())
                ON CONFLICT (event_id) DO NOTHING
                """, eventId, eventType);
        return inserted == 1;
    }
}
