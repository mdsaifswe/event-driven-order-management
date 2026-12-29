package com.example.ordermanagement.inventory;

import com.example.ordermanagement.order.dto.CreateOrderRequest;
import com.example.ordermanagement.order.dto.OrderItemRequest;
import com.example.ordermanagement.order.dto.OrderResponse;
import com.example.ordermanagement.order.entity.OrderStatus;
import com.example.ordermanagement.order.service.OrderProcessingService;
import com.example.ordermanagement.order.service.OrderService;
import com.example.ordermanagement.product.dto.CreateProductRequest;
import com.example.ordermanagement.product.dto.ProductResponse;
import com.example.ordermanagement.product.service.ProductService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class InventoryConcurrencyIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private ProductService productService;
    @Autowired
    private OrderService orderService;
    @Autowired
    private OrderProcessingService orderProcessingService;

    @Test
    void testA_limitedStock10Units100ConcurrentRequests() throws Exception {
        ProductResponse product = productService.create(
                new CreateProductRequest("Limited SKU", "10 units", new BigDecimal("10.00"), 10));

        List<UUID> orderIds = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            OrderResponse created = orderService.createOrder(
                    "limited-" + UUID.randomUUID(),
                    new CreateOrderRequest("cust-" + i, List.of(new OrderItemRequest(product.id(), 1)))
            );
            orderIds.add(created.id());
        }

        runConcurrently(orderIds.stream()
                .<Runnable>map(id -> () -> orderProcessingService.processOrderReservation(id))
                .toList(), 32);

        long confirmed = orderIds.stream()
                .map(id -> orderService.getById(id).status())
                .filter(s -> s == OrderStatus.CONFIRMED)
                .count();
        ProductResponse after = productService.getById(product.id());

        assertThat(confirmed).isEqualTo(10);
        assertThat(after.availableStock()).isEqualTo(0);
    }

    @Test
    void testB_lastAvailableItem() throws Exception {
        ProductResponse product = productService.create(
                new CreateProductRequest("Last Item", "1 unit", new BigDecimal("50.00"), 1));

        List<UUID> orderIds = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            orderIds.add(orderService.createOrder(
                    "last-" + UUID.randomUUID(),
                    new CreateOrderRequest("cust-" + i, List.of(new OrderItemRequest(product.id(), 1)))
            ).id());
        }

        runConcurrently(orderIds.stream()
                .<Runnable>map(id -> () -> orderProcessingService.processOrderReservation(id))
                .toList(), 20);

        long confirmed = orderIds.stream()
                .map(id -> orderService.getById(id).status())
                .filter(s -> s == OrderStatus.CONFIRMED)
                .count();
        assertThat(confirmed).isEqualTo(1);
        assertThat(productService.getById(product.id()).availableStock()).isEqualTo(0);
    }

    @Test
    void testE_multiProductRollbackLeavesZeroPartialChanges() {
        ProductResponse p1 = productService.create(
                new CreateProductRequest("In Stock", "10 units", new BigDecimal("10.00"), 10));
        ProductResponse p2 = productService.create(
                new CreateProductRequest("Out of Stock", "0 units", new BigDecimal("20.00"), 0));

        OrderResponse order = orderService.createOrder(
                "multi-rollback-" + UUID.randomUUID(),
                new CreateOrderRequest("cust-e", List.of(
                        new OrderItemRequest(p1.id(), 4),
                        new OrderItemRequest(p2.id(), 1)
                ))
        );

        orderProcessingService.processOrderReservation(order.id());

        assertThat(orderService.getById(order.id()).status()).isEqualTo(OrderStatus.FAILED);
        assertThat(productService.getById(p1.id()).availableStock()).isEqualTo(10);
        assertThat(productService.getById(p2.id()).availableStock()).isEqualTo(0);
    }

    @Test
    void testF_cancellationRaceWithReservation() throws Exception {
        for (int round = 0; round < 10; round++) {
            ProductResponse product = productService.create(
                    new CreateProductRequest("Race SKU " + round, "Race", new BigDecimal("15.00"), 5));
            OrderResponse order = orderService.createOrder(
                    "race-" + round + "-" + UUID.randomUUID(),
                    new CreateOrderRequest("cust-race", List.of(new OrderItemRequest(product.id(), 3)))
            );

            runConcurrently(List.of(
                    () -> orderProcessingService.processOrderReservation(order.id()),
                    () -> orderService.cancelOrder(order.id())
            ), 2);

            OrderResponse finalOrder = orderService.getById(order.id());
            ProductResponse finalProduct = productService.getById(product.id());

            assertThat(finalOrder.status()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(finalProduct.availableStock()).isEqualTo(5);
        }
    }

    private void runConcurrently(List<Runnable> tasks, int threads) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();

        for (Runnable task : tasks) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                task.run();
                return null;
            }));
        }
        ready.await();
        start.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();
    }
}
