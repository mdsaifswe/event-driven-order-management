package com.example.ordermanagement.outbox.publisher;

import com.example.ordermanagement.messaging.producer.OrderEventProducer;
import com.example.ordermanagement.monitoring.OutboxMetrics;
import com.example.ordermanagement.outbox.entity.OutboxEventRecord;
import com.example.ordermanagement.outbox.repository.OutboxRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Component
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final OutboxRepository outboxRepository;
    private final OrderEventProducer orderEventProducer;
    private final OutboxMetrics outboxMetrics;
    private final TransactionTemplate transactionTemplate;
    private final int batchSize;
    private final Duration leaseDuration;
    private final int maxRetries;
    private final long baseBackoffMs;

    public OutboxPublisher(
            OutboxRepository outboxRepository,
            OrderEventProducer orderEventProducer,
            OutboxMetrics outboxMetrics,
            TransactionTemplate transactionTemplate,
            @Value("${outbox.batch-size:50}") int batchSize,
            @Value("${outbox.lease-seconds:30}") long leaseSeconds,
            @Value("${outbox.max-retries:10}") int maxRetries,
            @Value("${outbox.base-backoff-ms:500}") long baseBackoffMs) {
        this.outboxRepository = outboxRepository;
        this.orderEventProducer = orderEventProducer;
        this.outboxMetrics = outboxMetrics;
        this.transactionTemplate = transactionTemplate;
        this.batchSize = batchSize;
        this.leaseDuration = Duration.ofSeconds(leaseSeconds);
        this.maxRetries = maxRetries;
        this.baseBackoffMs = baseBackoffMs;
    }

    @Scheduled(fixedDelayString = "${outbox.poll-interval-ms:200}")
    public void publishPendingEvents() {
        List<OutboxEventRecord> batch = transactionTemplate.execute(
                status -> outboxRepository.claimBatch(batchSize, leaseDuration)
        );
        if (batch == null || batch.isEmpty()) {
            return;
        }

        for (OutboxEventRecord event : batch) {
            MDC.put("orderId", event.aggregateId().toString());
            MDC.put("eventId", event.id().toString());
            try {
                orderEventProducer.publishOrderCreated(event.aggregateId(), event.payload());
                transactionTemplate.executeWithoutResult(status -> outboxRepository.markPublished(event.id()));
                outboxMetrics.recordPublished(Duration.between(event.createdAt(), Instant.now()));
            } catch (Exception ex) {
                outboxMetrics.incrementFailure();
                Duration backoff = Duration.ofMillis(baseBackoffMs * (1L << Math.min(event.retryCount(), 8)));
                log.warn("Failed to publish outbox event {} (attempt {}): {}",
                        event.id(), event.retryCount() + 1, ex.getMessage());
                transactionTemplate.executeWithoutResult(status -> outboxRepository.markRetryOrFailed(
                        event.id(),
                        event.retryCount(),
                        maxRetries,
                        backoff,
                        ex.getMessage()
                ));
            } finally {
                MDC.remove("orderId");
                MDC.remove("eventId");
            }
        }
    }
}
