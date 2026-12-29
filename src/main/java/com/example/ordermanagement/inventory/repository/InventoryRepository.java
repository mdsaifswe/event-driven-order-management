package com.example.ordermanagement.inventory.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public class InventoryRepository {

    private final JdbcTemplate jdbcTemplate;

    public InventoryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean reserveStock(UUID productId, int quantity) {
        int updated = jdbcTemplate.update("""
                UPDATE products
                SET available_stock = available_stock - ?,
                    updated_at = NOW()
                WHERE id = ?
                  AND available_stock >= ?
                """, quantity, productId, quantity);
        return updated == 1;
    }

    public boolean releaseStock(UUID productId, int quantity) {
        int updated = jdbcTemplate.update("""
                UPDATE products
                SET available_stock = available_stock + ?,
                    updated_at = NOW()
                WHERE id = ?
                """, quantity, productId);
        return updated == 1;
    }
}
