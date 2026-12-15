package dev.spotlock.order.payment;

import java.util.UUID;

import dev.spotlock.order.messaging.OrderEvents;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class PaymentConfirmation {
    private final JdbcTemplate jdbc;
    private final OrderEvents events;

    PaymentConfirmation(OrderEvents events, JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.events = events;
    }

    @Transactional
    public boolean confirm(String event, UUID order, String intent, String currency, long received) {
        if (jdbc.update("INSERT INTO processed_stripe_event(event_id) VALUES (?) ON CONFLICT DO NOTHING", event) == 0) {
            return false;
        }
        jdbc.execute("SET LOCAL ROLE spotlock_payment_lookup");
        jdbc.queryForMap("""
                SELECT set_config('spotlock.intent_id', ?, true), set_config('spotlock.order_id', ?, true) AS oid
                """, intent, order.toString());
        var tenants = jdbc.queryForList("""
                SELECT tenant_id FROM checkout_order WHERE id = ? AND payment_intent_id = ?
                """, UUID.class, order, intent);
        if (tenants.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment is not linked to this order.");
        }
        var tenant = tenants.getFirst();
        jdbc.execute("SET LOCAL ROLE spotlock_order_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenant.toString());
        var amounts = jdbc.queryForList("""
                SELECT total FROM checkout_order WHERE tenant_id = ? AND id = ? AND payment_intent_id = ?
                    AND currency = upper(?) AND total > 0
                """, java.math.BigDecimal.class, tenant, order, intent, currency);
        if (amounts.isEmpty() || StripePaymentGateway.minorUnits(amounts.getFirst(),
                currency.toUpperCase(java.util.Locale.ROOT)) != received) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment does not match the order total.");
        }
        int changed = jdbc.update("""
                UPDATE checkout_order SET status = 'CONFIRMED'
                WHERE tenant_id = ? AND id = ? AND payment_intent_id = ?
                    AND status = 'PENDING_PAYMENT' AND hold_expires_at > clock_timestamp()
                """, tenant, order, intent);
        if (changed == 0 && !Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT status = 'CONFIRMED' FROM checkout_order
                WHERE tenant_id = ? AND id = ? AND payment_intent_id = ?
                """, Boolean.class, tenant, order, intent))) {
            // Leave late payments retryable until the compensation flow handles them.
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order cannot accept payment.");
        }
        if (changed == 1) {
            events.confirmed(tenant, order);
        }
        return changed == 1;
    }
}
