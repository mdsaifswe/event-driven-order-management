package com.example.ordermanagement.messaging.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.retrytopic.DestinationTopic;
import org.springframework.kafka.retrytopic.RetryTopicNamesProviderFactory;
import org.springframework.kafka.retrytopic.SuffixingRetryTopicNamesProviderFactory;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
public class KafkaTopicConfig {

    @Value("${kafka.topics.order-created:order-created}")
    private String orderCreatedTopic;

    @Value("${kafka.topics.order-processing-dlt:order-processing-dlt}")
    private String orderProcessingDltTopic;

    @Bean
    public NewTopic orderCreatedTopic() {
        return TopicBuilder.name(orderCreatedTopic)
                .partitions(6)
                .replicas(1)
                .build();
    }

    @Bean
    public NewTopic orderProcessingDltTopic() {
        return TopicBuilder.name(orderProcessingDltTopic)
                .partitions(3)
                .replicas(1)
                .build();
    }

    @Bean
    public RetryTopicNamesProviderFactory retryTopicNamesProviderFactory() {
        SuffixingRetryTopicNamesProviderFactory delegate = new SuffixingRetryTopicNamesProviderFactory();
        return properties -> {
            RetryTopicNamesProviderFactory.RetryTopicNamesProvider base =
                    delegate.createRetryTopicNamesProvider(properties);
            if (!properties.isDltTopic()) {
                return base;
            }
            return new SuffixingRetryTopicNamesProviderFactory.SuffixingRetryTopicNamesProvider(properties) {
                @Override
                public String getTopicName(String topic) {
                    return orderProcessingDltTopic;
                }
            };
        };
    }
}
