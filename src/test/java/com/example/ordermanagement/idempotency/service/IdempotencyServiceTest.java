package com.example.ordermanagement.idempotency.service;

import com.example.ordermanagement.common.exception.IdempotencyConflictException;
import com.example.ordermanagement.idempotency.entity.IdempotencyKey;
import com.example.ordermanagement.idempotency.repository.IdempotencyKeyRepository;
import com.example.ordermanagement.order.dto.CreateOrderRequest;
import com.example.ordermanagement.order.dto.OrderItemRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    @Mock
    private IdempotencyKeyRepository idempotencyKeyRepository;

    @InjectMocks
    private IdempotencyService idempotencyService;

    @Test
    void canonicalHashIsOrderIndependentForItems() {
        UUID p1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID p2 = UUID.fromString("00000000-0000-0000-0000-000000000002");

        CreateOrderRequest req1 = new CreateOrderRequest("cust-1", List.of(
                new OrderItemRequest(p1, 2),
                new OrderItemRequest(p2, 5)
        ));
        CreateOrderRequest req2 = new CreateOrderRequest("cust-1", List.of(
                new OrderItemRequest(p2, 5),
                new OrderItemRequest(p1, 2)
        ));

        assertThat(idempotencyService.computeCanonicalHash(req1))
                .isEqualTo(idempotencyService.computeCanonicalHash(req2));
    }

    @Test
    void findExistingOrderIdThrowsConflictOnHashMismatch() throws Exception {
        UUID orderId = UUID.randomUUID();
        IdempotencyKey key = new IdempotencyKeyStub("key-1", "hash-a", orderId);
        when(idempotencyKeyRepository.findByIdempotencyKey("key-1")).thenReturn(Optional.of(key));

        assertThatThrownBy(() -> idempotencyService.findExistingOrderId("key-1", "hash-b"))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    private static final class IdempotencyKeyStub extends IdempotencyKey {
        private IdempotencyKeyStub(String key, String hash, UUID orderId) throws Exception {
            setField("idempotencyKey", key);
            setField("requestHash", hash);
            setField("orderId", orderId);
        }

        private void setField(String name, Object value) throws Exception {
            Field f = IdempotencyKey.class.getDeclaredField(name);
            f.setAccessible(true);
            f.set(this, value);
        }
    }
}
