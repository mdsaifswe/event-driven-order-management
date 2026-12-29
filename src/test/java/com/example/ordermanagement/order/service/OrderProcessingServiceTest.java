package com.example.ordermanagement.order.service;

import com.example.ordermanagement.common.exception.InsufficientStockException;
import com.example.ordermanagement.inventory.service.InventoryService;
import com.example.ordermanagement.messaging.consumer.ProcessedEventRepository;
import com.example.ordermanagement.monitoring.OrderMetrics;
import com.example.ordermanagement.order.entity.Order;
import com.example.ordermanagement.order.entity.OrderItem;
import com.example.ordermanagement.order.entity.OrderStatus;
import com.example.ordermanagement.order.repository.OrderRepository;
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
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderProcessingServiceTest {

    @Mock
    private OrderRepository orderRepository;
    @Mock
    private InventoryService inventoryService;
    @Mock
    private ProcessedEventRepository processedEventRepository;
    @Mock
    private ProductCacheService productCacheService;

    private OrderProcessingService createService() {
        TransactionTemplate txTemplate = new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(mock(TransactionStatus.class));
            }
        };
        return new OrderProcessingService(orderRepository, inventoryService, processedEventRepository, productCacheService, new OrderMetrics(new SimpleMeterRegistry()), txTemplate);
    }

    @Test
    void skipsDuplicateEventWithoutReservingInventory() {
        OrderProcessingService service = createService();
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(processedEventRepository.markProcessedIfAbsent(eventId, "ORDER_CREATED")).thenReturn(false);

        service.processOrderCreatedEvent(eventId, orderId);

        verify(orderRepository, never()).findByIdForUpdate(any());
        verify(inventoryService, never()).reserveForOrder(any());
    }

    @Test
    void confirmsPendingOrderWhenInventoryReserved() {
        OrderProcessingService service = createService();
        Order order = new Order("cust-1", BigDecimal.TEN);
        order.addItem(new OrderItem(UUID.randomUUID(), 1, BigDecimal.TEN));
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));

        service.processOrderReservation(order.getId());

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        verify(inventoryService).reserveForOrder(any());
        verify(orderRepository).save(order);
    }

    @Test
    void skipsReservationIfOrderAlreadyCancelled() {
        OrderProcessingService service = createService();
        Order order = new Order("cust-1", BigDecimal.TEN);
        order.markCancelled();
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));

        service.processOrderReservation(order.getId());

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        verify(inventoryService, never()).reserveForOrder(any());
    }

    @Test
    void marksOrderFailedOnInsufficientStock() {
        OrderProcessingService service = createService();
        UUID pid = UUID.randomUUID();
        Order order = new Order("cust-1", BigDecimal.TEN);
        order.addItem(new OrderItem(pid, 2, BigDecimal.TEN));
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        doThrow(new InsufficientStockException(pid, 2)).when(inventoryService).reserveForOrder(any());

        service.processOrderReservation(order.getId());

        assertThat(order.getStatus()).isEqualTo(OrderStatus.FAILED);
        assertThat(order.getFailureReason()).contains("Insufficient stock");
    }
}
