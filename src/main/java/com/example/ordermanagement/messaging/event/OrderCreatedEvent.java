package com.example.ordermanagement.messaging.event;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderCreatedEvent(
        UUID eventId,
        String eventType,
        int schemaVersion,
        UUID orderId,
        Instant occurredAt,
        Payload payload
) {
    public record Payload(String customerId, List<ItemPayload> items) {
    }

    public record ItemPayload(UUID productId, int quantity) {
    }
}
