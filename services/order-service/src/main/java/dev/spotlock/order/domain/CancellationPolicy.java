package dev.spotlock.order.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;

public record CancellationPolicy(int freeUntilHoursBefore, int partialRefundPercent,
                                 int partialUntilHoursBefore, boolean noRefundAfter) {
    public static final CancellationPolicy DEFAULT = new CancellationPolicy(48, 50, 24, true);

    public CancellationPolicy {
        if (partialUntilHoursBefore < 0 || freeUntilHoursBefore <= partialUntilHoursBefore
                || partialRefundPercent < 0 || partialRefundPercent > 100 || !noRefundAfter) {
            throw new IllegalArgumentException("Invalid cancellation policy");
        }
    }

    public BigDecimal refund(BigDecimal paid, String currency, Instant start, Instant requested) {
        var remaining = Duration.between(requested, start);
        if (!remaining.isPositive() || paid.signum() < 0) {
            throw new IllegalArgumentException("Expected a future booking and a nonnegative payment");
        }
        if (remaining.compareTo(Duration.ofHours(freeUntilHoursBefore)) >= 0) {
            return paid;
        }
        if (remaining.compareTo(Duration.ofHours(partialUntilHoursBefore)) < 0) {
            return BigDecimal.ZERO;
        }
        int scale = Currency.getInstance(currency).getDefaultFractionDigits();
        return paid.multiply(BigDecimal.valueOf(partialRefundPercent)).movePointLeft(2)
                .setScale(scale, RoundingMode.HALF_UP).min(paid);
    }
}
