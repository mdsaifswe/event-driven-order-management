package com.example.ordermanagement.outbox.entity;

import java.time.Instant;
import java.util.UUID;

public record OutboxEventRecord(
        UUID id,
        UUID aggregateId,
        String eventType,
        String payload,
        int retryCount,
        Instant createdAt
) {
}
