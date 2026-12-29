package com.example.ordermanagement.messaging.producer;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
public class OrderEventProducer {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final String orderCreatedTopic;
    private final long sendTimeoutSeconds;

    public OrderEventProducer(
            KafkaTemplate<String, String> kafkaTemplate,
            @Value("${kafka.topics.order-created:order-created}") String orderCreatedTopic,
            @Value("${kafka.producer.send-timeout-seconds:5}") long sendTimeoutSeconds) {
        this.kafkaTemplate = kafkaTemplate;
        this.orderCreatedTopic = orderCreatedTopic;
        this.sendTimeoutSeconds = sendTimeoutSeconds;
    }

    public void publishOrderCreated(UUID orderId, String payloadJson) throws Exception {
        kafkaTemplate.send(orderCreatedTopic, orderId.toString(), payloadJson)
                .get(sendTimeoutSeconds, TimeUnit.SECONDS);
    }
}
