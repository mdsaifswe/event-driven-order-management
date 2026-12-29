package com.example.ordermanagement.inventory.service;

import com.example.ordermanagement.common.exception.InsufficientStockException;
import com.example.ordermanagement.inventory.repository.InventoryRepository;
import com.example.ordermanagement.order.entity.OrderItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InventoryServiceTest {

    @Mock
    private InventoryRepository inventoryRepository;

    @InjectMocks
    private InventoryService inventoryService;

    @Test
    void reserveForOrderLocksProductsInDeterministicUuidOrder() {
        UUID smaller = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID larger = UUID.fromString("00000000-0000-0000-0000-000000000002");

        OrderItem itemB = new OrderItem(larger, 2, BigDecimal.TEN);
        OrderItem itemA = new OrderItem(smaller, 1, BigDecimal.TEN);

        when(inventoryRepository.reserveStock(smaller, 1)).thenReturn(true);
        when(inventoryRepository.reserveStock(larger, 2)).thenReturn(true);

        inventoryService.reserveForOrder(List.of(itemB, itemA));

        InOrder order = inOrder(inventoryRepository);
        order.verify(inventoryRepository).reserveStock(smaller, 1);
        order.verify(inventoryRepository).reserveStock(larger, 2);
    }

    @Test
    void reserveForOrderThrowsOnInsufficientStock() {
        UUID id = UUID.randomUUID();
        OrderItem item = new OrderItem(id, 5, BigDecimal.TEN);
        when(inventoryRepository.reserveStock(id, 5)).thenReturn(false);

        assertThatThrownBy(() -> inventoryService.reserveForOrder(List.of(item)))
                .isInstanceOf(InsufficientStockException.class);
    }
}
