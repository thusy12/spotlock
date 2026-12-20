package dev.spotlock.order.checkout;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import dev.spotlock.order.domain.CancellationPolicy;
import dev.spotlock.order.messaging.OrderEvents;
import dev.spotlock.order.payment.PaymentConfirmation;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Repository
class CancellationStore {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final PaymentConfirmation payments;
    private final OrderEvents events;

    CancellationStore(JdbcTemplate jdbc, JsonMapper json, PaymentConfirmation payments, OrderEvents events) {
        this.jdbc = jdbc;
        this.json = json;
        this.payments = payments;
        this.events = events;
    }

    @Transactional
    public Quote preview(UUID tenant, UUID order) {
        return lock(tenant, order).quote(Instant.now(), json);
    }

    @Transactional
    public Quote cancel(UUID tenant, UUID order, BigDecimal expected) {
        return apply(tenant, order, expected, null);
    }

    enum RefundChoice { POLICY, FULL }
    private record StaffAction(String actor, RefundChoice choice) {}

    @Transactional
    public Quote staffPreview(UUID tenant, UUID order, RefundChoice choice) {
        return lock(tenant, order).staffQuote(Instant.now(), json, choice);
    }

    @Transactional
    public Quote staffCancel(UUID tenant, UUID order, BigDecimal expected, String actor, RefundChoice choice) {
        return apply(tenant, order, expected, new StaffAction(actor, choice));
    }

    private Quote apply(UUID tenant, UUID order, BigDecimal expected, StaffAction staff) {
        // A whole order can be cancelled only once, even across different request keys.
        var booking = lock(tenant, order);
        var now = Instant.now();
        var quote = staff == null ? booking.quote(now, json) : booking.staffQuote(now, json, staff.choice());
        if (quote.cancelled()) {
            return quote;
        }
        if (expected.compareTo(quote.refund()) != 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Refund changed. Review the new amount.");
        }
        int invalidated = jdbc.update("""
                UPDATE ticket SET status = 'CANCELLED'
                WHERE tenant_id = ? AND order_id = ? AND status = 'VALID'
                """, tenant, order);
        if (invalidated != booking.quantity()) {
            throw unavailable();
        }
        jdbc.update("""
                UPDATE checkout_order SET status = 'CANCELLED', cancelled_at = ?, cancellation_refund = ?
                WHERE tenant_id = ? AND id = ?
                """, now.atOffset(ZoneOffset.UTC), quote.refund(), tenant, order);
        if (!booking.offline()) {
            payments.refundCancellation(tenant, order, booking.intent(), quote.refund(), quote.currency());
        }
        if (staff != null) {
            jdbc.update("""
                    INSERT INTO staff_cancellation_audit (tenant_id, order_id, actor, refund_choice, refund, currency)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, tenant, order, staff.actor(), staff.choice().name(), quote.refund(), quote.currency());
        }
        events.cancelled(tenant, order);
        return new Quote(quote.refund(), quote.currency(), true, false, null);
    }

    private Booking lock(UUID tenant, UUID order) {
        jdbc.execute("SET LOCAL ROLE spotlock_order_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenant.toString());
        var row = jdbc.query("""
                SELECT offline_method IS NOT NULL AS offline, status, starts_at, total, currency, payment_intent_id, cancellation_policy, cancellation_refund,
                       (SELECT sum((line->>'quantity')::integer) FROM jsonb_array_elements(tier_snapshot) line) AS quantity,
                       EXISTS (SELECT 1 FROM refund_request r WHERE r.tenant_id = o.tenant_id
                               AND r.order_id = o.id AND completed_at IS NOT NULL) AS refunded
                FROM checkout_order o WHERE tenant_id = ? AND id = ? FOR UPDATE
                """, (rs, index) -> new Booking(rs.getString("status"), rs.getObject("starts_at", OffsetDateTime.class),
                rs.getBigDecimal("total"), rs.getString("currency"), rs.getString("payment_intent_id"),
                rs.getString("cancellation_policy"), rs.getBigDecimal("cancellation_refund"),
                rs.getInt("quantity"), rs.getBoolean("refunded"), rs.getBoolean("offline")), tenant, order).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found."));
        if (row.previous() == null) {
            var valid = jdbc.queryForObject("""
                    SELECT count(*) FROM ticket WHERE tenant_id = ? AND order_id = ? AND status = 'VALID'
                    """, Integer.class, tenant, order);
            if (row.quantity() <= 0 || valid != row.quantity()) {
                throw unavailable();
            }
        }
        return row;
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "This booking cannot be cancelled online.");
    }

    record Quote(BigDecimal refund, String currency, boolean cancelled, boolean refunded, CancellationPolicy policy) {}

    private record Booking(String status, OffsetDateTime start, BigDecimal total, String currency,
                           String intent, String policy, BigDecimal previous, int quantity, boolean refunded, boolean offline) {
        Quote staffQuote(Instant now, JsonMapper json, RefundChoice choice) {
            if (previous != null) {
                return quote(now, json);
            }
            if (!"CONFIRMED".equals(status)) {
                throw unavailable();
            }
            if (choice == RefundChoice.FULL) {
                return new Quote(total, currency, false, false, null);
            }
            if (start != null && !start.toInstant().isAfter(now)) {
                return new Quote(BigDecimal.ZERO, currency, false, false, null);
            }
            return quote(now, json);
        }

        Quote quote(Instant now, JsonMapper json) {
            if (previous != null) {
                return new Quote(previous, currency, true, refunded, null);
            }
            if (!"CONFIRMED".equals(status) || start == null || !start.toInstant().isAfter(now)) {
                throw unavailable();
            }
            try {
                var rules = parsePolicy(json);
                return new Quote(rules.refund(total, currency, start.toInstant(), now), currency, false, false, rules);
            } catch (JacksonException | IllegalArgumentException invalidPolicy) {
                throw unavailable();
            }
        }

        private CancellationPolicy parsePolicy(JsonMapper json) {
            if (policy == null || policy.isBlank()) {
                return CancellationPolicy.DEFAULT;
            }
            var fields = json.readTree(policy);
            if (!fields.path("freeUntilHoursBefore").isIntegralNumber()
                    || !fields.path("partialUntilHoursBefore").isIntegralNumber()
                    || !fields.path("partialRefundPercent").isIntegralNumber()
                    || !fields.path("noRefundAfter").isBoolean()) {
                throw unavailable();
            }
            return json.treeToValue(fields, CancellationPolicy.class);
        }
    }
}
