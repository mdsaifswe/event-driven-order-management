package com.example.ordermanagement.monitoring;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class OutboxMetrics {

    private final Counter publishedCounter;
    private final Counter publicationFailureCounter;
    private final Timer publicationDelayTimer;

    public OutboxMetrics(MeterRegistry registry, JdbcTemplate jdbcTemplate) {
        this.publishedCounter = Counter.builder("outbox.published")
                .description("Total outbox events published to Kafka")
                .register(registry);
        this.publicationFailureCounter = Counter.builder("outbox.publication.failures")
                .description("Total outbox event publication failures")
                .register(registry);
        this.publicationDelayTimer = Timer.builder("outbox.publication.delay")
                .description("Delay between outbox event creation and Kafka publication")
                .publishPercentileHistogram()
                .register(registry);

        Gauge.builder("outbox.pending.count", jdbcTemplate, tpl -> {
                    Long count = tpl.queryForObject(
                            "SELECT COUNT(*) FROM outbox_events WHERE status IN ('PENDING', 'PROCESSING')",
                            Long.class
                    );
                    return count != null ? count.doubleValue() : 0.0;
                })
                .description("Current number of pending/processing outbox events")
                .register(registry);

        Gauge.builder("outbox.oldest.pending.age.seconds", jdbcTemplate, tpl -> {
                    Double age = tpl.queryForObject(
                            "SELECT COALESCE(EXTRACT(EPOCH FROM (NOW() - MIN(created_at))), 0) FROM outbox_events WHERE status IN ('PENDING', 'PROCESSING')",
                            Double.class
                    );
                    return age != null ? age : 0.0;
                })
                .description("Age in seconds of the oldest pending outbox event")
                .register(registry);
    }

    public void recordPublished(Duration delay) {
        publishedCounter.increment();
        publicationDelayTimer.record(delay);
    }

    public void incrementFailure() {
        publicationFailureCounter.increment();
    }
}
