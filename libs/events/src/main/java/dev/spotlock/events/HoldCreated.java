package dev.spotlock.events;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record HoldCreated(UUID holdId, UUID slotId, int quantity, List<String> seatIds, Instant expiresAt) {
    public static final String TYPE = "hold.created";
    public static final String TOPIC = "booking.holds";
    public static final int VERSION = 1;

    public HoldCreated {
        seatIds = List.copyOf(seatIds);
    }
}
