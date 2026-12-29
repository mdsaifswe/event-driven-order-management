package com.example.ordermanagement.messaging.consumer;

import com.example.ordermanagement.messaging.event.OrderCreatedEvent;
import com.example.ordermanagement.order.service.OrderProcessingService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.DltStrategy;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
public class OrderCreatedConsumer {

    private static final Logger log = LoggerFactory.getLogger(OrderCreatedConsumer.class);

    private final ObjectMapper objectMapper;
    private final OrderProcessingService orderProcessingService;
    private final Counter consumedCounter;
    private final Counter failureCounter;
    private final Counter dltCounter;

    public OrderCreatedConsumer(
            ObjectMapper objectMapper,
            OrderProcessingService orderProcessingService,
            MeterRegistry meterRegistry) {
        this.objectMapper = objectMapper;
        this.orderProcessingService = orderProcessingService;
        this.consumedCounter = Counter.builder("kafka.order.consumed")
                .description("Total Kafka order-created messages consumed")
                .register(meterRegistry);
        this.failureCounter = Counter.builder("kafka.order.failures")
                .description("Total Kafka order-created processing failures")
                .register(meterRegistry);
        this.dltCounter = Counter.builder("kafka.order.dlt")
                .description("Total Kafka messages routed to DLT")
                .register(meterRegistry);
    }

    @RetryableTopic(
            attempts = "${kafka.retry.attempts:4}",
            backoff = @Backoff(
                    delayExpression = "${kafka.retry.initial-delay-ms:1000}",
                    multiplierExpression = "${kafka.retry.multiplier:2.0}"
            ),
            include = {TransientDataAccessException.class, TransactionException.class},
            dltStrategy = DltStrategy.FAIL_ON_ERROR
    )
    @KafkaListener(
            topics = "${kafka.topics.order-created:order-created}",
            groupId = "${spring.kafka.consumer.group-id:order-management-group}"
    )
    public void consume(String payload, Acknowledgment acknowledgment) {
        OrderCreatedEvent event;
        try {
            event = objectMapper.readValue(payload, OrderCreatedEvent.class);
        } catch (JsonProcessingException ex) {
            log.error("Unparseable OrderCreatedEvent payload routed straight to DLT: {}", ex.getMessage());
            throw new IllegalArgumentException("Invalid OrderCreatedEvent JSON", ex);
        }

        MDC.put("orderId", event.orderId().toString());
        MDC.put("eventId", event.eventId().toString());
        try {
            consumedCounter.increment();
            orderProcessingService.processOrderCreatedEvent(event.eventId(), event.orderId());
            acknowledgment.acknowledge();
        } catch (RuntimeException ex) {
            failureCounter.increment();
            throw ex;
        } finally {
            MDC.remove("orderId");
            MDC.remove("eventId");
        }
    }

    @DltHandler
    public void handleDlt(
            String payload,
            @Header(name = KafkaHeaders.RECEIVED_TOPIC, required = false) String topic,
            @Header(name = KafkaHeaders.EXCEPTION_MESSAGE, required = false) String exceptionMessage,
            Acknowledgment acknowledgment) {
        dltCounter.increment();
        log.error("Message routed to DLT topic={} error={} payload={}", topic, exceptionMessage, payload);
        acknowledgment.acknowledge();
    }
}
