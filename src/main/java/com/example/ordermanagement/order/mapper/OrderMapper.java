package com.example.ordermanagement.order.mapper;

import com.example.ordermanagement.order.dto.OrderItemResponse;
import com.example.ordermanagement.order.dto.OrderResponse;
import com.example.ordermanagement.order.entity.Order;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class OrderMapper {

    public OrderResponse toResponse(Order order) {
        List<OrderItemResponse> items = order.getItems().stream()
                .map(item -> new OrderItemResponse(
                        item.getId(),
                        item.getProductId(),
                        item.getQuantity(),
                        item.getUnitPrice()
                ))
                .toList();

        return new OrderResponse(
                order.getId(),
                order.getCustomerId(),
                order.getStatus(),
                order.getTotalAmount(),
                order.getFailureReason(),
                items,
                order.getCreatedAt(),
                order.getUpdatedAt()
        );
    }
}
