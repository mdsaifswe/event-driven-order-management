package com.example.ordermanagement.idempotency.repository;

import com.example.ordermanagement.idempotency.entity.IdempotencyKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, UUID> {

    Optional<IdempotencyKey> findByIdempotencyKey(String idempotencyKey);

    @Modifying
    @Query(value = """
            INSERT INTO idempotency_keys (id, idempotency_key, request_hash, order_id, created_at)
            VALUES (:id, :key, :hash, :orderId, :createdAt)
            ON CONFLICT (idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(
            @Param("id") UUID id,
            @Param("key") String key,
            @Param("hash") String hash,
            @Param("orderId") UUID orderId,
            @Param("createdAt") Instant createdAt
    );
}
