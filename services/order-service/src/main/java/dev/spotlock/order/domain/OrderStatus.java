package dev.spotlock.order.domain;

public enum OrderStatus {
    PENDING_PAYMENT,
    CONFIRMED,
    FAILED,
    EXPIRED,
    CANCELLED,
    REFUNDED;

    public OrderStatus transitionTo(OrderStatus target) {
        boolean allowed = switch (this) {
            case PENDING_PAYMENT -> target == CONFIRMED || target == FAILED || target == EXPIRED;
            case CONFIRMED -> target == CANCELLED || target == REFUNDED || target == EXPIRED;
            case FAILED, EXPIRED -> target == REFUNDED;
            case CANCELLED, REFUNDED -> false;
        };

        if (!allowed) {
            throw new IllegalStateException("Cannot transition an order from " + this + " to " + target + ".");
        }
        return target;
    }
}
