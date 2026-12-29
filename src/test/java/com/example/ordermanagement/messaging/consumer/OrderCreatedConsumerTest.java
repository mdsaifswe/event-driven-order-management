package com.example.ordermanagement.messaging.consumer;

import com.example.ordermanagement.messaging.event.OrderCreatedEvent;
import com.example.ordermanagement.order.service.OrderProcessingService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.kafka.support.Acknowledgment;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class OrderCreatedConsumerTest {

    @Mock
    private OrderProcessingService orderProcessingService;
    @Mock
    private Acknowledgment acknowledgment;

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void acknowledgesOffsetOnlyAfterSuccessfulProcessing() throws Exception {
        OrderCreatedConsumer consumer = new OrderCreatedConsumer(objectMapper, orderProcessingService, new SimpleMeterRegistry());
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        OrderCreatedEvent event = new OrderCreatedEvent(
                eventId, "ORDER_CREATED", 1, orderId, Instant.now(),
                new OrderCreatedEvent.Payload("cust-1", List.of())
        );

        consumer.consume(objectMapper.writeValueAsString(event), acknowledgment);

        verify(orderProcessingService).processOrderCreatedEvent(eventId, orderId);
        verify(acknowledgment).acknowledge();
    }

    @Test
    void doesNotAcknowledgeOnTransientDatabaseFailure() throws Exception {
        OrderCreatedConsumer consumer = new OrderCreatedConsumer(objectMapper, orderProcessingService, new SimpleMeterRegistry());
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        OrderCreatedEvent event = new OrderCreatedEvent(
                eventId, "ORDER_CREATED", 1, orderId, Instant.now(),
                new OrderCreatedEvent.Payload("cust-1", List.of())
        );
        doThrow(new QueryTimeoutException("DB timeout"))
                .when(orderProcessingService).processOrderCreatedEvent(eventId, orderId);

        String json = objectMapper.writeValueAsString(event);
        assertThatThrownBy(() -> consumer.consume(json, acknowledgment))
                .isInstanceOf(QueryTimeoutException.class);

        verify(acknowledgment, never()).acknowledge();
    }
}
