package dev.spotlock.ai.model;

import dev.spotlock.ai.application.port.out.PredictionPort.Features;

public record BookingHistory(Features booking, boolean noShow) {
    public BookingHistory {
        validate(booking);
    }

    static void validate(Features booking) {
        if (booking == null || booking.quantity() < 1
                || booking.checkoutTime() == null || booking.checkoutTime().isNegative()
                || booking.leadTime() == null || booking.leadTime().isNegative()) {
            throw new IllegalArgumentException("A positive party size and both non-negative durations are required");
        }
    }
}
