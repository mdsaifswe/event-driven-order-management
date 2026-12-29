package com.example.ordermanagement.product.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record UpdateStockRequest(
        @NotNull(message = "Available stock is required")
        @Min(value = 0, message = "Available stock must not be negative")
        Integer availableStock
) {
}
