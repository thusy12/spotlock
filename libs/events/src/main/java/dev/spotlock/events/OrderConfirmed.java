package dev.spotlock.events;

import java.util.UUID;

public record OrderConfirmed(UUID orderId, UUID holdId, UUID slotId, int quantity) {
    public static final String TOPIC = "orders";
    public static final String TYPE = "order.confirmed";
    public static final int VERSION = 1;
}
