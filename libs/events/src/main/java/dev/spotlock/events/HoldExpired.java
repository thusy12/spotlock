package dev.spotlock.events;

import java.time.Instant;
import java.util.UUID;

public record HoldExpired(UUID holdId, UUID slotId, int quantity, Instant expiresAt) {
    public static final String TYPE = "hold.expired";
    public static final int VERSION = 1;
}
