package com.example.ordermanagement.order.service;

import com.example.ordermanagement.common.exception.InvalidOrderStateException;
import com.example.ordermanagement.common.exception.ResourceNotFoundException;
import com.example.ordermanagement.common.response.PageResponse;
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
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class OrderService {

    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;
    private final IdempotencyService idempotencyService;
    private final InventoryService inventoryService;
    private final OutboxService outboxService;
    private final ProductCacheService productCacheService;
    private final OrderMetrics orderMetrics;
    private final OrderMapper orderMapper;
    private final TransactionTemplate transactionTemplate;

    public OrderService(
            OrderRepository orderRepository,
            ProductRepository productRepository,
            IdempotencyService idempotencyService,
            InventoryService inventoryService,
            OutboxService outboxService,
            ProductCacheService productCacheService,
            OrderMetrics orderMetrics,
            OrderMapper orderMapper,
            TransactionTemplate transactionTemplate) {
        this.orderRepository = orderRepository;
        this.productRepository = productRepository;
        this.idempotencyService = idempotencyService;
        this.inventoryService = inventoryService;
        this.outboxService = outboxService;
        this.productCacheService = productCacheService;
        this.orderMetrics = orderMetrics;
        this.orderMapper = orderMapper;
        this.transactionTemplate = transactionTemplate;
    }

    public OrderResponse createOrder(String idempotencyKey, CreateOrderRequest request) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key header must not be blank");
        }
        String trimmedKey = idempotencyKey.trim();
        validateNoDuplicateProducts(request.items());
        String requestHash = idempotencyService.computeCanonicalHash(request);

        Optional<UUID> existingOrderId = idempotencyService.findExistingOrderId(trimmedKey, requestHash);
        if (existingOrderId.isPresent()) {
            return getById(existingOrderId.get());
        }

        try {
            return transactionTemplate.execute(status -> createOrderInTransaction(trimmedKey, requestHash, request));
        } catch (DuplicateIdempotencyRaceException race) {
            UUID winningOrderId = idempotencyService.resolveWinningOrderId(trimmedKey, requestHash);
            return getById(winningOrderId);
        }
    }

    @Transactional(readOnly = true)
    public OrderResponse getById(UUID id) {
        Order order = orderRepository.findWithItemsById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + id));
        return orderMapper.toResponse(order);
    }

    @Transactional(readOnly = true)
    public PageResponse<OrderResponse> list(Pageable pageable) {
        Page<OrderResponse> page = orderRepository.findAllBy(pageable).map(orderMapper::toResponse);
        return PageResponse.from(page);
    }

    public OrderResponse cancelOrder(UUID id) {
        record CancelResult(OrderResponse response, List<UUID> releasedProductIds) {}
        CancelResult result = transactionTemplate.execute(status -> {
            Order order = orderRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + id));

            if (order.getStatus() == OrderStatus.CANCELLED) {
                return new CancelResult(orderMapper.toResponse(order), List.of());
            }
            if (order.getStatus() == OrderStatus.FAILED) {
                throw new InvalidOrderStateException("Cannot cancel a FAILED order: " + id);
            }

            OrderStatus previousStatus = order.getStatus();
            order.markCancelled();
            List<UUID> releasedIds = List.of();
            if (previousStatus == OrderStatus.CONFIRMED) {
                inventoryService.releaseForOrder(order.getItems());
                releasedIds = order.getItems().stream().map(OrderItem::getProductId).toList();
            }
            return new CancelResult(orderMapper.toResponse(orderRepository.save(order)), releasedIds);
        });
        if (result != null && !result.releasedProductIds().isEmpty()) {
            productCacheService.evictAll(result.releasedProductIds());
        }
        if (result != null && result.response().status() == OrderStatus.CANCELLED) {
            orderMetrics.incrementCancelled();
        }
        return result != null ? result.response() : null;
    }

    private OrderResponse createOrderInTransaction(
            String idempotencyKey,
            String requestHash,
            CreateOrderRequest request) {

        List<UUID> productIds = request.items().stream()
                .map(OrderItemRequest::productId)
                .toList();

        Map<UUID, Product> productsById = productRepository.findAllById(productIds).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));

        BigDecimal totalAmount = BigDecimal.ZERO;
        List<OrderItem> orderItems = new java.util.ArrayList<>(request.items().size());

        for (OrderItemRequest itemReq : request.items()) {
            Product product = productsById.get(itemReq.productId());
            if (product == null) {
                throw new ResourceNotFoundException("Product not found: " + itemReq.productId());
            }
            BigDecimal lineTotal = product.getPrice().multiply(BigDecimal.valueOf(itemReq.quantity()));
            totalAmount = totalAmount.add(lineTotal);
            orderItems.add(new OrderItem(product.getId(), itemReq.quantity(), product.getPrice()));
        }

        Order order = new Order(request.customerId().trim(), totalAmount);
        orderItems.forEach(order::addItem);
        Order saved = orderRepository.saveAndFlush(order);

        boolean claimed = idempotencyService.tryClaimKey(idempotencyKey, requestHash, saved.getId());
        if (!claimed) {
            throw new DuplicateIdempotencyRaceException();
        }

        outboxService.recordOrderCreatedEvent(saved);
        orderMetrics.incrementCreated();

        return orderMapper.toResponse(saved);
    }

    private void validateNoDuplicateProducts(List<OrderItemRequest> items) {
        Set<UUID> seen = new HashSet<>();
        for (OrderItemRequest item : items) {
            if (!seen.add(item.productId())) {
                throw new IllegalArgumentException("Duplicate productId in order items: " + item.productId());
            }
        }
    }

    private static final class DuplicateIdempotencyRaceException extends RuntimeException {
    }
}
