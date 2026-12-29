package com.example.ordermanagement.inventory.service;

import com.example.ordermanagement.common.exception.InsufficientStockException;
import com.example.ordermanagement.inventory.repository.InventoryRepository;
import com.example.ordermanagement.order.entity.OrderItem;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;

@Service
public class InventoryService {

    private final InventoryRepository inventoryRepository;

    public InventoryService(InventoryRepository inventoryRepository) {
        this.inventoryRepository = inventoryRepository;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void reserveForOrder(List<OrderItem> items) {
        List<OrderItem> sorted = items.stream()
                .sorted(Comparator.comparing(OrderItem::getProductId))
                .toList();

        for (OrderItem item : sorted) {
            boolean reserved = inventoryRepository.reserveStock(item.getProductId(), item.getQuantity());
            if (!reserved) {
                throw new InsufficientStockException(item.getProductId(), item.getQuantity());
            }
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void releaseForOrder(List<OrderItem> items) {
        List<OrderItem> sorted = items.stream()
                .sorted(Comparator.comparing(OrderItem::getProductId))
                .toList();

        for (OrderItem item : sorted) {
            boolean released = inventoryRepository.releaseStock(item.getProductId(), item.getQuantity());
            if (!released) {
                throw new IllegalStateException("Failed to release stock for missing product: " + item.getProductId());
            }
        }
    }
}
