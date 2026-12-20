package dev.spotlock.events;

import java.time.Instant;
import java.util.UUID;

public record OrderConfirmed(UUID orderId, UUID holdId, UUID slotId, int quantity, Instant startsAt, Instant endsAt) {
    public OrderConfirmed(UUID orderId, UUID holdId, UUID slotId, int quantity) {
        this(orderId, holdId, slotId, quantity, null, null);
    }

    public static final String TOPIC = "orders";
    public static final String TYPE = "order.confirmed";
    public static final int VERSION = 1;
}
