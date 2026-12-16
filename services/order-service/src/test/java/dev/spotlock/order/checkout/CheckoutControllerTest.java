package dev.spotlock.order.checkout;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CheckoutControllerTest {
    private final BookingHoldClient.Hold hold = new BookingHoldClient.Hold(UUID.randomUUID(),
            UUID.randomUUID(), 3, 3, Instant.MAX, List.of(tier("Standard", "12.50", "LKR"),
            tier("Reduced", "8.25", "LKR"), tier("Other currency", "10.00", "USD")));

    @Test
    void snapshotsUnitAndExtendedPricesFromTheHold() {
        var lines = CheckoutController.snapshot(hold, List.of(
                new CheckoutController.TierRequest("Standard", 2),
                new CheckoutController.TierRequest("Reduced", 1)));
        assertThat(lines).containsExactly(
                new CheckoutController.Line("Standard", 2, new BigDecimal("12.50"), "LKR", new BigDecimal("25.00")),
                new CheckoutController.Line("Reduced", 1, new BigDecimal("8.25"), "LKR", new BigDecimal("8.25")));
    }

    @Test
    void rejectsUnknownRepeatedMixedCurrencyAndWrongQuantitySelections() {
        assertRejected(List.of(new CheckoutController.TierRequest("Unknown", 3)));
        assertRejected(List.of(new CheckoutController.TierRequest("Standard", 2)));
        assertRejected(List.of(new CheckoutController.TierRequest("Standard", 1),
                new CheckoutController.TierRequest("Standard", 2)));
        assertRejected(List.of(new CheckoutController.TierRequest("Standard", 1),
                new CheckoutController.TierRequest("Other currency", 2)));
    }

    @Test
    void rejectsAHoldAboveTheCurrentLimitEvenWhenTiersMatch() {
        var reduced = new BookingHoldClient.Hold(hold.tenantId(), hold.slotId(), 3, 2,
                hold.expiresAt(), hold.priceTiers());
        assertThatThrownBy(() -> CheckoutController.snapshot(reduced,
                List.of(new CheckoutController.TierRequest("Standard", 3))))
                .isInstanceOfSatisfying(CheckoutException.class, error ->
                        assertThat(error.reason()).isEqualTo(CheckoutException.Reason.CUSTOMER_LIMIT));
    }

    private void assertRejected(List<CheckoutController.TierRequest> selections) {
        assertThatThrownBy(() -> CheckoutController.snapshot(hold, selections))
                .isInstanceOfSatisfying(CheckoutException.class, error ->
                        assertThat(error.reason()).isEqualTo(CheckoutException.Reason.INVALID_TIERS));
    }

    private static BookingHoldClient.PriceTier tier(String name, String amount, String currency) {
        return new BookingHoldClient.PriceTier(name, new BookingHoldClient.Price(new BigDecimal(amount), currency));
    }
}
