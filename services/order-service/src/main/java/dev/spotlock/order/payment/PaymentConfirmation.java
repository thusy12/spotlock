package dev.spotlock.order.payment;

import java.util.UUID;

import dev.spotlock.order.messaging.OrderEvents;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PaymentConfirmation {
    private final JdbcTemplate jdbc;
    private final OrderEvents events;

    PaymentConfirmation(OrderEvents events, JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.events = events;
    }

    @Transactional
    public void process(String event, UUID order, String intent, String currency, long received, boolean failed) {
        if (jdbc.update("INSERT INTO processed_stripe_event(event_id) VALUES (?) ON CONFLICT DO NOTHING", event) == 0) {
            return;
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
                    AND currency = upper(?) AND total > 0 FOR UPDATE
                """, java.math.BigDecimal.class, tenant, order, intent, currency);
        if (amounts.isEmpty() || StripePaymentGateway.minorUnits(amounts.getFirst(),
                currency.toUpperCase(java.util.Locale.ROOT)) != received) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment does not match the order total.");
        }
        String status = jdbc.queryForObject("SELECT status FROM checkout_order WHERE tenant_id = ? AND id = ?",
                String.class, tenant, order);
        if ("CONFIRMED".equals(status) || "CANCELLED".equals(status) || "REFUNDED".equals(status)) {
            return;
        }
        if (failed) {
            if ("PENDING_PAYMENT".equals(status)) {
                fail(tenant, order, "FAILED");
            }
            return;
        }
        if (jdbc.update("""
                UPDATE checkout_order SET status = 'CONFIRMED'
                WHERE tenant_id = ? AND id = ? AND status = 'PENDING_PAYMENT'
                    AND hold_expires_at > clock_timestamp()
                """, tenant, order) == 1) {
            events.confirmed(tenant, order);
            return;
        }
        if ("PENDING_PAYMENT".equals(status)) {
            fail(tenant, order, "EXPIRED");
        }
        if ("FAILED".equals(status) || "EXPIRED".equals(status) || "PENDING_PAYMENT".equals(status)) {
            queueRefund(tenant, order, intent, received, currency.toUpperCase(java.util.Locale.ROOT));
        } else {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order cannot accept payment.");
        }
    }

    // Called after the hold listener locks the matching order in tenant scope.
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void expired(UUID tenant, UUID order, boolean captured, String intent,
                        java.math.BigDecimal total, String currency) {
        fail(tenant, order, "EXPIRED");
        if (captured && total.signum() > 0) {
            queueRefund(tenant, order, intent, StripePaymentGateway.minorUnits(total, currency), currency);
        }
    }

    private void fail(UUID tenant, UUID order, String status) {
        jdbc.update("UPDATE checkout_order SET status = ? WHERE tenant_id = ? AND id = ?", status, tenant, order);
        events.failed(tenant, order);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void refundCancellation(UUID tenant, UUID order, String intent, java.math.BigDecimal amount, String currency) {
        if (amount.signum() > 0) {
            queueRefund(tenant, order, intent, StripePaymentGateway.minorUnits(amount, currency), currency);
        }
    }

    private void queueRefund(UUID tenant, UUID order, String intent, long amount, String currency) {
        jdbc.update("""
                INSERT INTO refund_request (tenant_id, order_id, intent_id, amount, currency)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                """, tenant, order, intent, amount, currency);
    }
}
