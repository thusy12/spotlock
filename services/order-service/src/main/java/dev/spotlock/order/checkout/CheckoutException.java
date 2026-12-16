package dev.spotlock.order.checkout;

class CheckoutException extends RuntimeException {
    enum Reason { HOLD_UNAVAILABLE, BOOKING_UNAVAILABLE, INVALID_TIERS, CUSTOMER_LIMIT, ORDER_EXISTS, PAYMENT_CONFLICT }

    private final Reason reason;

    CheckoutException(Reason reason) {
        this.reason = reason;
    }

    Reason reason() {
        return reason;
    }
}
