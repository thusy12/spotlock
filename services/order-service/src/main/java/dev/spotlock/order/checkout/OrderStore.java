package dev.spotlock.order.checkout;

import java.time.ZoneOffset;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
class OrderStore {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    OrderStore(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional
    public void insert(BookingHoldClient.Hold hold, CheckoutController.Customer customer,
                       CheckoutController.Order order) {
        jdbc.execute("SET LOCAL ROLE spotlock_order_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, hold.tenantId().toString());
        var expiresAt = hold.expiresAt().atOffset(ZoneOffset.UTC);
        int inserted = jdbc.update("""
                INSERT INTO checkout_order (id, tenant_id, hold_id, slot_id, hold_expires_at, status,
                        customer_name, customer_email, customer_phone, currency, subtotal, fees, total, tier_snapshot)
                SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)
                WHERE CAST(? AS timestamptz) > clock_timestamp()
                ON CONFLICT (hold_id) DO NOTHING
                """, order.id(), hold.tenantId(), order.holdId(), hold.slotId(), expiresAt, order.status().name(),
                customer.name().trim(), customer.email().trim(), customer.phone(), order.currency(),
                order.subtotal(), order.fees(), order.total(), json.writeValueAsString(order.tiers()), expiresAt);
        if (inserted == 0) {
            boolean expired = Boolean.TRUE.equals(jdbc.queryForObject("SELECT ? <= clock_timestamp()",
                    Boolean.class, expiresAt));
            throw new CheckoutException(expired ? CheckoutException.Reason.HOLD_UNAVAILABLE
                    : CheckoutException.Reason.ORDER_EXISTS);
        }
    }
}
