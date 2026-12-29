package com.example.ordermanagement.order.service;

import com.example.ordermanagement.common.exception.InsufficientStockException;
import com.example.ordermanagement.common.exception.ResourceNotFoundException;
import com.example.ordermanagement.inventory.service.InventoryService;
import com.example.ordermanagement.messaging.consumer.ProcessedEventRepository;
import com.example.ordermanagement.monitoring.OrderMetrics;
import com.example.ordermanagement.outbox.service.OutboxService;
import com.example.ordermanagement.order.entity.Order;
import com.example.ordermanagement.order.entity.OrderItem;
import com.example.ordermanagement.order.entity.OrderStatus;
import com.example.ordermanagement.order.repository.OrderRepository;
import com.example.ordermanagement.product.service.ProductCacheService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

@Service
public class OrderProcessingService {

    private static final Logger log = LoggerFactory.getLogger(OrderProcessingService.class);

    private final OrderRepository orderRepository;
    private final InventoryService inventoryService;
    private final ProcessedEventRepository processedEventRepository;
    private final ProductCacheService productCacheService;
    private final OrderMetrics orderMetrics;
    private final TransactionTemplate transactionTemplate;

    public OrderProcessingService(
            OrderRepository orderRepository,
            InventoryService inventoryService,
            ProcessedEventRepository processedEventRepository,
            ProductCacheService productCacheService,
            OrderMetrics orderMetrics,
            TransactionTemplate transactionTemplate) {
        this.orderRepository = orderRepository;
        this.inventoryService = inventoryService;
        this.processedEventRepository = processedEventRepository;
        this.productCacheService = productCacheService;
        this.orderMetrics = orderMetrics;
        this.transactionTemplate = transactionTemplate;
    }

    public void processOrderCreatedEvent(UUID eventId, UUID orderId) {
        try {
            List<UUID> reservedProductIds = transactionTemplate.execute(status -> {
                if (!processedEventRepository.markProcessedIfAbsent(eventId, OutboxService.EVENT_TYPE_ORDER_CREATED)) {
                    log.info("Skipping duplicate event {} for order {}", eventId, orderId);
                    return List.of();
                }
                return reserveOrderInternal(orderId);
            });
            if (reservedProductIds != null && !reservedProductIds.isEmpty()) {
                productCacheService.evictAll(reservedProductIds);
            }
        } catch (InsufficientStockException ex) {
            log.warn("Permanent business failure for order {} (event {}): {}", orderId, eventId, ex.getMessage());
            markEventProcessedAndFailOrder(eventId, orderId, ex.getMessage());
        }
    }

    public void processOrderReservation(UUID orderId) {
        try {
            List<UUID> reservedProductIds = transactionTemplate.execute(status -> reserveOrderInternal(orderId));
            if (reservedProductIds != null && !reservedProductIds.isEmpty()) {
                productCacheService.evictAll(reservedProductIds);
            }
        } catch (InsufficientStockException ex) {
            log.warn("Inventory reservation failed for order {}: {}", orderId, ex.getMessage());
            transactionTemplate.executeWithoutResult(status -> markOrderFailedIfPending(orderId, ex.getMessage()));
        }
    }

    private List<UUID> reserveOrderInternal(UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));

        if (order.getStatus() != OrderStatus.PENDING) {
            log.info("Skipping reservation for order {} in non-PENDING status {}", orderId, order.getStatus());
            return List.of();
        }

        inventoryService.reserveForOrder(order.getItems());
        order.markConfirmed();
        orderRepository.save(order);
        orderMetrics.incrementConfirmed();
        log.info("Order {} confirmed and inventory reserved", orderId);
        return order.getItems().stream().map(OrderItem::getProductId).toList();
    }

    private void markEventProcessedAndFailOrder(UUID eventId, UUID orderId, String reason) {
        transactionTemplate.executeWithoutResult(status -> {
            processedEventRepository.markProcessedIfAbsent(eventId, OutboxService.EVENT_TYPE_ORDER_CREATED);
            markOrderFailedIfPending(orderId, reason);
        });
    }

    private void markOrderFailedIfPending(UUID orderId, String reason) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));
        if (order.getStatus() == OrderStatus.PENDING) {
            order.markFailed(reason);
            orderRepository.save(order);
            orderMetrics.incrementFailed();
            orderMetrics.incrementInventoryFailure();
        }
    }
}
