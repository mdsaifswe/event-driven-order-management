package com.example.ordermanagement.product.service;

import com.example.ordermanagement.product.dto.ProductResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

@Service
public class ProductCacheService {

    private static final Logger log = LoggerFactory.getLogger(ProductCacheService.class);
    private static final String KEY_PREFIX = "product:";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final Duration ttl;
    private final Counter hitCounter;
    private final Counter missCounter;
    private final Counter failureCounter;

    public ProductCacheService(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry,
            @Value("${cache.products.enabled:true}") boolean enabled,
            @Value("${cache.products.ttl-seconds:60}") long ttlSeconds) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.ttl = Duration.ofSeconds(ttlSeconds);
        this.hitCounter = Counter.builder("cache.hits")
                .tag("cache", "products")
                .description("Total Redis cache hits for products")
                .register(meterRegistry);
        this.missCounter = Counter.builder("cache.misses")
                .tag("cache", "products")
                .description("Total Redis cache misses for products")
                .register(meterRegistry);
        this.failureCounter = Counter.builder("redis.failures")
                .tag("cache", "products")
                .description("Total Redis failures with safe DB fallback")
                .register(meterRegistry);
    }

    public Optional<ProductResponse> get(UUID productId) {
        if (!enabled) {
            return Optional.empty();
        }
        try {
            String raw = redisTemplate.opsForValue().get(key(productId));
            if (raw == null) {
                missCounter.increment();
                return Optional.empty();
            }
            ProductResponse response = objectMapper.readValue(raw, ProductResponse.class);
            hitCounter.increment();
            return Optional.of(response);
        } catch (Exception ex) {
            failureCounter.increment();
            log.warn("Redis read failed for product {}; falling back to PostgreSQL: {}", productId, ex.getMessage());
            return Optional.empty();
        }
    }

    public void put(ProductResponse response) {
        if (!enabled) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(response);
            redisTemplate.opsForValue().set(key(response.id()), json, ttl);
        } catch (Exception ex) {
            failureCounter.increment();
            log.warn("Redis write failed for product {}: {}", response.id(), ex.getMessage());
        }
    }

    public void evict(UUID productId) {
        if (!enabled) {
            return;
        }
        try {
            redisTemplate.delete(key(productId));
        } catch (Exception ex) {
            failureCounter.increment();
            log.warn("Redis evict failed for product {}: {}", productId, ex.getMessage());
        }
    }

    public void evictAll(Collection<UUID> productIds) {
        if (!enabled || productIds == null || productIds.isEmpty()) {
            return;
        }
        try {
            redisTemplate.delete(productIds.stream().map(this::key).toList());
        } catch (Exception ex) {
            failureCounter.increment();
            log.warn("Redis bulk evict failed for {} products: {}", productIds.size(), ex.getMessage());
        }
    }

    private String key(UUID productId) {
        return KEY_PREFIX + productId;
    }
}
