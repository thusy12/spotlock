package dev.spotlock.order.domain;

import java.util.Set;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static dev.spotlock.order.domain.OrderStatus.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OrderStatusTest {
    @ParameterizedTest
    @EnumSource(OrderStatus.class)
    void enforcesTheOrderLifecycle(OrderStatus current) {
        Set<OrderStatus> allowed = switch (current) {
            case PENDING_PAYMENT -> Set.of(CONFIRMED, FAILED, EXPIRED);
            case CONFIRMED -> Set.of(CANCELLED, REFUNDED, EXPIRED);
            case FAILED, EXPIRED -> Set.of(REFUNDED);
            default -> Set.of();
        };

        for (var target : OrderStatus.values()) {
            if (allowed.contains(target)) {
                assertEquals(target, current.transitionTo(target));
            } else {
                assertThrows(IllegalStateException.class, () -> current.transitionTo(target));
            }
        }
    }
}
