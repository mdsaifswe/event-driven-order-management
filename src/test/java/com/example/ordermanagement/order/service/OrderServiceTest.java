package com.example.ordermanagement.order.service;

import com.example.ordermanagement.common.exception.InvalidOrderStateException;
import com.example.ordermanagement.common.exception.ResourceNotFoundException;
import com.example.ordermanagement.idempotency.service.IdempotencyService;
import com.example.ordermanagement.inventory.service.InventoryService;
import com.example.ordermanagement.monitoring.OrderMetrics;
import com.example.ordermanagement.order.dto.CreateOrderRequest;
import com.example.ordermanagement.order.dto.OrderItemRequest;
import com.example.ordermanagement.order.dto.OrderResponse;
import com.example.ordermanagement.order.entity.Order;
import com.example.ordermanagement.order.entity.OrderItem;
import com.example.ordermanagement.order.entity.OrderStatus;
import com.example.ordermanagement.order.mapper.OrderMapper;
import com.example.ordermanagement.order.repository.OrderRepository;
import com.example.ordermanagement.outbox.service.OutboxService;
import com.example.ordermanagement.product.entity.Product;
import com.example.ordermanagement.product.repository.ProductRepository;
import com.example.ordermanagement.product.service.ProductCacheService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;
    @Mock
    private ProductRepository productRepository;
    @Mock
    private IdempotencyService idempotencyService;
    @Mock
    private InventoryService inventoryService;
    @Mock
    private OutboxService outboxService;
    @Mock
    private ProductCacheService productCacheService;

    private final OrderMapper orderMapper = new OrderMapper();

    private OrderService createService() {
        TransactionTemplate txTemplate = new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(mock(TransactionStatus.class));
            }
        };
        return new OrderService(orderRepository, productRepository, idempotencyService, inventoryService, outboxService, productCacheService, new OrderMetrics(new SimpleMeterRegistry()), orderMapper, txTemplate);
    }

    @Test
    void createOrderCalculatesTotalAndReturnsPending() {
        OrderService service = createService();
        Product p1 = new Product("Keyboard", "Mech", new BigDecimal("50.00"), 10);
        Product p2 = new Product("Mouse", "Opt", new BigDecimal("25.50"), 10);
        CreateOrderRequest req = new CreateOrderRequest("cust-1", List.of(
                new OrderItemRequest(p1.getId(), 2),
                new OrderItemRequest(p2.getId(), 1)
        ));

        when(idempotencyService.computeCanonicalHash(req)).thenReturn("hash123");
        when(idempotencyService.findExistingOrderId("key-1", "hash123")).thenReturn(Optional.empty());
        when(productRepository.findAllById(any())).thenReturn(List.of(p1, p2));
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(idempotencyService.tryClaimKey(any(), any(), any())).thenReturn(true);

        OrderResponse res = service.createOrder("key-1", req);

        assertThat(res.status()).isEqualTo(OrderStatus.PENDING);
        assertThat(res.totalAmount()).isEqualByComparingTo("125.50");
        assertThat(res.items()).hasSize(2);
    }

    @Test
    void createOrderRejectsDuplicateProductsInRequest() {
        OrderService service = createService();
        UUID pid = UUID.randomUUID();
        CreateOrderRequest req = new CreateOrderRequest("cust-1", List.of(
                new OrderItemRequest(pid, 1),
                new OrderItemRequest(pid, 2)
        ));

        assertThatThrownBy(() -> service.createOrder("key-1", req))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Duplicate productId");
    }

    @Test
    void createOrderThrowsWhenProductMissing() {
        OrderService service = createService();
        UUID missingId = UUID.randomUUID();
        CreateOrderRequest req = new CreateOrderRequest("cust-1", List.of(new OrderItemRequest(missingId, 1)));

        when(idempotencyService.computeCanonicalHash(req)).thenReturn("hash123");
        when(idempotencyService.findExistingOrderId("key-1", "hash123")).thenReturn(Optional.empty());
        when(productRepository.findAllById(any())).thenReturn(List.of());

        assertThatThrownBy(() -> service.createOrder("key-1", req))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void cancelConfirmedOrderReleasesInventoryOnce() {
        OrderService service = createService();
        Order order = new Order("cust-1", BigDecimal.TEN);
        order.addItem(new OrderItem(UUID.randomUUID(), 2, BigDecimal.TEN));
        order.markConfirmed();
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderResponse res = service.cancelOrder(order.getId());

        assertThat(res.status()).isEqualTo(OrderStatus.CANCELLED);
        org.mockito.Mockito.verify(inventoryService).releaseForOrder(any());

        // Second cancel is idempotent and does not release again
        OrderResponse second = service.cancelOrder(order.getId());
        assertThat(second.status()).isEqualTo(OrderStatus.CANCELLED);
        org.mockito.Mockito.verify(inventoryService, org.mockito.Mockito.times(1)).releaseForOrder(any());
    }

    @Test
    void cancelFailedOrderThrowsConflict() {
        OrderService service = createService();
        Order order = new Order("cust-1", BigDecimal.TEN);
        order.markFailed("Insufficient stock");
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> service.cancelOrder(order.getId()))
                .isInstanceOf(InvalidOrderStateException.class);
    }
}
