package dev.spotlock.order.payment;

import java.math.BigDecimal;
import java.util.UUID;

public interface PaymentGateway {
    Intent createIntent(UUID orderId, BigDecimal total, String currency);

    record Intent(String id, String clientSecret) {}

    class Unavailable extends RuntimeException {}
    class InvalidAmount extends RuntimeException {}
}
