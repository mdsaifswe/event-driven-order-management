package com.example.ordermanagement.idempotency.service;

import com.example.ordermanagement.common.exception.IdempotencyConflictException;
import com.example.ordermanagement.idempotency.entity.IdempotencyKey;
import com.example.ordermanagement.idempotency.repository.IdempotencyKeyRepository;
import com.example.ordermanagement.order.dto.CreateOrderRequest;
import com.example.ordermanagement.order.dto.OrderItemRequest;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

@Service
public class IdempotencyService {

    private final IdempotencyKeyRepository idempotencyKeyRepository;

    public IdempotencyService(IdempotencyKeyRepository idempotencyKeyRepository) {
        this.idempotencyKeyRepository = idempotencyKeyRepository;
    }

    public String computeCanonicalHash(CreateOrderRequest request) {
        StringBuilder canonical = new StringBuilder();
        canonical.append(request.customerId().trim()).append('|');
        request.items().stream()
                .sorted(Comparator.comparing(OrderItemRequest::productId))
                .forEach(item -> canonical
                        .append(item.productId())
                        .append(':')
                        .append(item.quantity())
                        .append(';'));

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    public Optional<UUID> findExistingOrderId(String idempotencyKey, String requestHash) {
        return idempotencyKeyRepository.findByIdempotencyKey(idempotencyKey)
                .map(existing -> verifyAndExtractOrderId(existing, idempotencyKey, requestHash));
    }

    public boolean tryClaimKey(String idempotencyKey, String requestHash, UUID orderId) {
        int inserted = idempotencyKeyRepository.insertIfAbsent(
                UUID.randomUUID(),
                idempotencyKey,
                requestHash,
                orderId,
                Instant.now()
        );
        return inserted == 1;
    }

    public UUID resolveWinningOrderId(String idempotencyKey, String requestHash) {
        IdempotencyKey existing = idempotencyKeyRepository.findByIdempotencyKey(idempotencyKey)
                .orElseThrow(() -> new IllegalStateException("Idempotency key missing after conflict: " + idempotencyKey));
        return verifyAndExtractOrderId(existing, idempotencyKey, requestHash);
    }

    private UUID verifyAndExtractOrderId(IdempotencyKey existing, String idempotencyKey, String requestHash) {
        if (!existing.getRequestHash().equals(requestHash)) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key '" + idempotencyKey + "' was already used with a different request payload"
            );
        }
        return existing.getOrderId();
    }
}
