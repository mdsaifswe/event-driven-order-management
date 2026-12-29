package com.example.ordermanagement.product.service;

import com.example.ordermanagement.product.dto.ProductResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProductCacheServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void returnsEmptyAndTracksMetricOnCacheMiss() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ProductCacheService service = new ProductCacheService(redisTemplate, objectMapper, registry, true, 60);
        UUID id = UUID.randomUUID();
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("product:" + id)).thenReturn(null);

        assertThat(service.get(id)).isEmpty();
        assertThat(registry.get("cache.misses").counter().count()).isEqualTo(1.0);
    }

    @Test
    void returnsCachedProductOnHit() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ProductCacheService service = new ProductCacheService(redisTemplate, objectMapper, registry, true, 60);
        UUID id = UUID.randomUUID();
        ProductResponse expected = new ProductResponse(
                id, "Keyboard", "Mech", new BigDecimal("99.99"), 10, Instant.now(), Instant.now()
        );
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("product:" + id)).thenReturn(objectMapper.writeValueAsString(expected));

        Optional<ProductResponse> actual = service.get(id);

        assertThat(actual).isPresent();
        assertThat(actual.get().name()).isEqualTo("Keyboard");
        assertThat(registry.get("cache.hits").counter().count()).isEqualTo(1.0);
    }

    @Test
    void fallsBackSafelyWhenRedisIsUnavailable() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ProductCacheService service = new ProductCacheService(redisTemplate, objectMapper, registry, true, 60);
        UUID id = UUID.randomUUID();
        when(redisTemplate.opsForValue()).thenThrow(new RedisConnectionFailureException("Redis down"));

        assertThat(service.get(id)).isEmpty();
        assertThat(registry.get("redis.failures").counter().count()).isEqualTo(1.0);
    }
}
