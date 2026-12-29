package com.example.ordermanagement.outbox.publisher;

import com.example.ordermanagement.messaging.producer.OrderEventProducer;
import com.example.ordermanagement.monitoring.OutboxMetrics;
import com.example.ordermanagement.outbox.entity.OutboxEventRecord;
import com.example.ordermanagement.outbox.repository.OutboxRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OutboxPublisherTest {

    @Mock
    private OutboxRepository outboxRepository;
    @Mock
    private OrderEventProducer orderEventProducer;

    private OutboxPublisher createPublisher() {
        TransactionTemplate txTemplate = new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(mock(TransactionStatus.class));
            }
        };
        return new OutboxPublisher(outboxRepository, orderEventProducer, mock(OutboxMetrics.class), txTemplate, 50, 30, 5, 500);
    }

    @Test
    void marksEventPublishedAfterKafkaAck() throws Exception {
        OutboxPublisher publisher = createPublisher();
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        OutboxEventRecord record = new OutboxEventRecord(eventId, orderId, "ORDER_CREATED", "{}", 0, Instant.now());

        when(outboxRepository.claimBatch(50, Duration.ofSeconds(30))).thenReturn(List.of(record));

        publisher.publishPendingEvents();

        verify(orderEventProducer).publishOrderCreated(orderId, "{}");
        verify(outboxRepository).markPublished(eventId);
        verify(outboxRepository, never()).markRetryOrFailed(any(), eq(0), eq(5), any(), any());
    }

    @Test
    void recordsRetryWhenKafkaPublishFails() throws Exception {
        OutboxPublisher publisher = createPublisher();
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        OutboxEventRecord record = new OutboxEventRecord(eventId, orderId, "ORDER_CREATED", "{}", 1, Instant.now());

        when(outboxRepository.claimBatch(50, Duration.ofSeconds(30))).thenReturn(List.of(record));
        doThrow(new RuntimeException("Broker unavailable"))
                .when(orderEventProducer).publishOrderCreated(orderId, "{}");

        publisher.publishPendingEvents();

        verify(outboxRepository, never()).markPublished(eventId);
        verify(outboxRepository).markRetryOrFailed(eq(eventId), eq(1), eq(5), eq(Duration.ofMillis(1000)), eq("Broker unavailable"));
    }
}
