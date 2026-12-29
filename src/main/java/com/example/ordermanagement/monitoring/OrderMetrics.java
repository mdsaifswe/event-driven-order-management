package com.example.ordermanagement.monitoring;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
public class OrderMetrics {

    private final Counter ordersCreated;
    private final Counter ordersConfirmed;
    private final Counter ordersFailed;
    private final Counter ordersCancelled;
    private final Counter inventoryReservationFailures;

    public OrderMetrics(MeterRegistry registry) {
        this.ordersCreated = Counter.builder("orders.created")
                .description("Total orders accepted")
                .register(registry);
        this.ordersConfirmed = Counter.builder("orders.confirmed")
                .description("Total orders confirmed")
                .register(registry);
        this.ordersFailed = Counter.builder("orders.failed")
                .description("Total orders failed")
                .register(registry);
        this.ordersCancelled = Counter.builder("orders.cancelled")
                .description("Total orders cancelled")
                .register(registry);
        this.inventoryReservationFailures = Counter.builder("inventory.reservation.failures")
                .description("Total inventory reservation failures")
                .register(registry);
    }

    public void incrementCreated() {
        ordersCreated.increment();
    }

    public void incrementConfirmed() {
        ordersConfirmed.increment();
    }

    public void incrementFailed() {
        ordersFailed.increment();
    }

    public void incrementCancelled() {
        ordersCancelled.increment();
    }

    public void incrementInventoryFailure() {
        inventoryReservationFailures.increment();
    }
}
