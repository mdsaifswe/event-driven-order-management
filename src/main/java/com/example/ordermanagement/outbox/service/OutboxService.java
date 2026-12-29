package com.example.ordermanagement.outbox.service;

import com.example.ordermanagement.messaging.event.OrderCreatedEvent;
import com.example.ordermanagement.order.entity.Order;
import com.example.ordermanagement.outbox.repository.OutboxRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class OutboxService {

    public static final String EVENT_TYPE_ORDER_CREATED = "ORDER_CREATED";

    private final OutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;

    public OutboxService(OutboxRepository outboxRepository, ObjectMapper objectMapper) {
        this.outboxRepository = outboxRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID recordOrderCreatedEvent(Order order) {
        UUID eventId = UUID.randomUUID();
        Instant now = Instant.now();

        List<OrderCreatedEvent.ItemPayload> items = order.getItems().stream()
                .map(item -> new OrderCreatedEvent.ItemPayload(item.getProductId(), item.getQuantity()))
                .toList();

        OrderCreatedEvent event = new OrderCreatedEvent(
                eventId,
                EVENT_TYPE_ORDER_CREATED,
                1,
                order.getId(),
                now,
                new OrderCreatedEvent.Payload(order.getCustomerId(), items)
        );

        try {
            String json = objectMapper.writeValueAsString(event);
            outboxRepository.saveNewEvent(eventId, order.getId(), EVENT_TYPE_ORDER_CREATED, json, now);
            return eventId;
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize OrderCreatedEvent for order " + order.getId(), ex);
        }
    }
}
