package com.example.ordermanagement.common.exception;

import java.util.UUID;

public class InsufficientStockException extends RuntimeException {

    private final UUID productId;

    public InsufficientStockException(UUID productId, int requestedQuantity) {
        super("Insufficient stock for product " + productId + " (requested " + requestedQuantity + ")");
        this.productId = productId;
    }

    public UUID getProductId() {
        return productId;
    }
}
