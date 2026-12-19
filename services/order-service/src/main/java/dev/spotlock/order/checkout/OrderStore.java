package dev.spotlock.order.checkout;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import dev.spotlock.order.messaging.OrderEvents;
import dev.spotlock.order.checkout.CheckoutController.Customer;
import dev.spotlock.order.checkout.CheckoutController.Line;
import dev.spotlock.order.checkout.CheckoutController.Order;
import dev.spotlock.order.checkout.CheckoutController.Request;
import dev.spotlock.order.checkout.CheckoutController.TierRequest;
import dev.spotlock.order.domain.OrderStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class OrderStore {
    private static final TypeReference<List<Line>> TIER_SNAPSHOT = new TypeReference<>() {};
    private final JdbcTemplate jdbc;
    private final OrderEvents events;
    private final JsonMapper json;

    OrderStore(OrderEvents events, JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.events = events;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public Optional<Order> find(UUID tenant, Request request) {
        scope(tenant);
        return findWithinTenant(tenant, request);
    }

    @Transactional
    public Order insertOrResume(BookingHoldClient.Hold hold, Request request, Order order) {
        scope(hold.tenantId());
        var customer = request.customer();
        // Serialize different holds for the same guest. The next statement sees the previous commit.
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(? || lower(?), 0))",
                hold.tenantId() + ":" + hold.slotId() + ":", customer.email().trim());
        var expiresAt = hold.expiresAt().atOffset(ZoneOffset.UTC);
        int inserted = jdbc.update("""
                INSERT INTO checkout_order (id, tenant_id, hold_id, slot_id, hold_expires_at, status,
                        customer_name, customer_email, customer_phone, currency, subtotal, fees, total, tier_snapshot, starts_at, ends_at, cancellation_policy)
                SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?
                WHERE CAST(? AS timestamptz) > clock_timestamp()
                ON CONFLICT (hold_id) DO NOTHING
                """, order.id(), hold.tenantId(), order.holdId(), hold.slotId(), expiresAt, order.status().name(),
                customer.name().trim(), customer.email().trim(), customer.phone(), order.currency(),
                order.subtotal(), order.fees(), order.total(), json.writeValueAsString(order.tiers()),
                hold.startsAt() == null ? null : hold.startsAt().atOffset(ZoneOffset.UTC),
                hold.endsAt() == null ? null : hold.endsAt().atOffset(ZoneOffset.UTC), hold.cancellationPolicy(), expiresAt);
        if (inserted == 1) {
            // Count other orders only. A rejected insert rolls back before any outbox or Stripe work.
            long previous = jdbc.queryForObject("""
                    SELECT COALESCE(sum((line->>'quantity')::integer), 0)
                    FROM checkout_order CROSS JOIN LATERAL jsonb_array_elements(tier_snapshot) line
                    WHERE tenant_id = ? AND slot_id = ? AND lower(customer_email) = lower(?) AND id <> ?
                      AND (status = 'CONFIRMED'
                           OR (status = 'PENDING_PAYMENT' AND hold_expires_at > statement_timestamp()))
                    """, Long.class, hold.tenantId(), hold.slotId(), customer.email().trim(), order.id());
            if (previous + hold.quantity() > hold.maxPerOrder()) {
                throw new CheckoutException(CheckoutException.Reason.CUSTOMER_LIMIT);
            }
            if (order.status() == OrderStatus.CONFIRMED) {
                events.confirmed(hold.tenantId(), order.id());
            }
            return order;
        }
        return findWithinTenant(hold.tenantId(), request).orElseThrow(() ->
                new CheckoutException(CheckoutException.Reason.HOLD_UNAVAILABLE));
    }

    @Transactional
    public void attachPaymentIntent(UUID tenant, UUID orderId, String intentId) {
        scope(tenant);
        int updated = jdbc.update("""
                UPDATE checkout_order SET payment_intent_id = ?
                WHERE tenant_id = ? AND id = ? AND status = 'PENDING_PAYMENT'
                    AND hold_expires_at > clock_timestamp()
                    AND (payment_intent_id IS NULL OR payment_intent_id = ?)
                """, intentId, tenant, orderId, intentId);
        if (updated == 0) {
            throw new CheckoutException(CheckoutException.Reason.PAYMENT_CONFLICT);
        }
    }

    @Transactional
    public void confirmFree(UUID tenant, UUID orderId) {
        scope(tenant);
        int updated = jdbc.update("""
                UPDATE checkout_order SET status = 'CONFIRMED'
                WHERE tenant_id = ? AND id = ? AND status = 'PENDING_PAYMENT'
                    AND hold_expires_at > clock_timestamp() AND total = 0 AND payment_intent_id IS NULL
                """, tenant, orderId);
        if (updated == 1) {
            events.confirmed(tenant, orderId);
        } else if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM checkout_order WHERE tenant_id = ? AND id = ?
                    AND status = 'CONFIRMED' AND total = 0 AND payment_intent_id IS NULL)
                """, Boolean.class, tenant, orderId))) {
            throw new CheckoutException(CheckoutException.Reason.PAYMENT_CONFLICT);
        }
    }

    private Optional<Order> findWithinTenant(UUID tenant, Request request) {
        return jdbc.query("""
                SELECT id, hold_expires_at, status, customer_name, customer_email, customer_phone,
                       currency, subtotal, fees, total, tier_snapshot, hold_expires_at > clock_timestamp() AS active
                FROM checkout_order WHERE tenant_id = ? AND hold_id = ?
                """, (row, index) -> {
            if (!row.getBoolean("active")) {
                throw new CheckoutException(CheckoutException.Reason.HOLD_UNAVAILABLE);
            }
            var customer = new Customer(request.customer().name().trim(), request.customer().email().trim(),
                    request.customer().phone());
            var savedCustomer = new Customer(row.getString("customer_name"), row.getString("customer_email"),
                    row.getString("customer_phone"));
            List<Line> lines = json.readValue(row.getString("tier_snapshot"), TIER_SNAPSHOT);
            var savedSelections = lines.stream().map(line -> new TierRequest(line.name(), line.quantity())).toList();
            var status = OrderStatus.valueOf(row.getString("status"));
            if (!customer.equals(savedCustomer)
                    || !CheckoutController.normalizedSelections(request.tiers())
                            .equals(CheckoutController.normalizedSelections(savedSelections))
                    || (status != OrderStatus.PENDING_PAYMENT && status != OrderStatus.CONFIRMED)) {
                throw new CheckoutException(CheckoutException.Reason.ORDER_EXISTS);
            }
            int quantity = lines.stream().mapToInt(Line::quantity).sum();
            return new Order(row.getObject("id", UUID.class), request.holdId(), status, quantity,
                    row.getObject("hold_expires_at", OffsetDateTime.class).toInstant(), row.getString("currency"),
                    lines, row.getBigDecimal("subtotal"), row.getBigDecimal("fees"), row.getBigDecimal("total"), null);
        }, tenant, request.holdId()).stream().findFirst();
    }

    @Transactional(readOnly = true)
    public Optional<Receipt> receipt(UUID tenant, UUID order) {
        scope(tenant);
        return jdbc.query("""
                SELECT status, total, currency, hold_expires_at FROM checkout_order
                WHERE tenant_id = ? AND id = ?
                """, (row, index) -> new Receipt(order, row.getString("status"), row.getBigDecimal("total"),
                row.getString("currency"), row.getObject("hold_expires_at", OffsetDateTime.class).toInstant(),
                List.of()), tenant, order).stream().findFirst().map(receipt -> {
            if (!"CONFIRMED".equals(receipt.status())) {
                return receipt;
            }
            var tickets = jdbc.query("""
                    SELECT position, qr_payload FROM ticket
                    WHERE tenant_id = ? AND order_id = ? AND status = 'VALID' ORDER BY position
                    """, (row, index) -> new IssuedTicket(row.getInt(1), row.getString(2)), tenant, order);
            return new Receipt(order, receipt.status(), receipt.total(), receipt.currency(),
                    receipt.holdExpiresAt(), tickets);
        });
    }

    @Transactional(readOnly = true)
    public List<BookingRow> bookings(UUID tenant, Instant from, Instant to, String status) {
        scope(tenant);
        return jdbc.query("""
                SELECT id, customer_name, customer_email, status, total, currency, starts_at, ends_at, slot_id,
                       confirmation_sent_at IS NOT NULL AND status = 'CONFIRMED' AND ends_at > clock_timestamp() AS resendable,
                       (SELECT sum((item->>'quantity')::integer) FROM jsonb_array_elements(tier_snapshot) item) AS quantity
                FROM checkout_order
                WHERE tenant_id = ? AND starts_at >= ? AND starts_at < ?
                  AND (? = 'ALL' OR status = ?)
                  AND (status <> 'PENDING_PAYMENT' OR hold_expires_at > clock_timestamp())
                ORDER BY starts_at DESC, id
                """, (row, index) -> new BookingRow(row.getObject("id", UUID.class),
                row.getString("customer_name"), row.getString("customer_email"), row.getString("status"),
                row.getBigDecimal("total"), row.getString("currency"),
                row.getObject("starts_at", OffsetDateTime.class).toInstant(),
                row.getObject("ends_at", OffsetDateTime.class).toInstant(), row.getObject("slot_id", UUID.class),
                row.getInt("quantity"), row.getBoolean("resendable")), tenant,
                from.atOffset(ZoneOffset.UTC), to.atOffset(ZoneOffset.UTC), status, status);
    }

    @Transactional
    public boolean requestResend(UUID tenant, UUID order) {
        scope(tenant);
        int updated = jdbc.update("""
                UPDATE checkout_order SET confirmation_sent_at = NULL
                WHERE tenant_id = ? AND id = ? AND status = 'CONFIRMED'
                  AND confirmation_sent_at IS NOT NULL AND ends_at > clock_timestamp()
                """, tenant, order);
        if (updated == 0) {
            return false;
        }
        events.resend(tenant, order);
        return true;
    }

    record BookingRow(UUID id, String name, String email, String status, java.math.BigDecimal total,
                      String currency, Instant startsAt, Instant endsAt, UUID slotId, int quantity, boolean resendable) {}

    @Transactional(readOnly = true)
    public Optional<Schedule> delivery(UUID tenant, UUID order) {
        scope(tenant);
        return jdbc.query("""
                SELECT customer_email, starts_at, ends_at FROM checkout_order
                WHERE tenant_id = ? AND id = ? AND status = 'CONFIRMED'
                  AND ends_at > clock_timestamp() AND confirmation_sent_at IS NULL
                """, (row, index) -> new Schedule(row.getString(1),
                row.getObject(2, OffsetDateTime.class).toInstant(),
                row.getObject(3, OffsetDateTime.class).toInstant()), tenant, order).stream().findFirst();
    }

    @Transactional
    public void markDelivered(UUID tenant, UUID order) {
        scope(tenant);
        jdbc.update("""
                UPDATE checkout_order SET confirmation_sent_at = clock_timestamp()
                WHERE tenant_id = ? AND id = ? AND status = 'CONFIRMED' AND confirmation_sent_at IS NULL
                """, tenant, order);
    }

    enum NoticeKind { CANCELLATION, REFUND }

    record Notice(String email, java.math.BigDecimal amount, String currency) {}

    @Transactional(readOnly = true)
    public Optional<Notice> pendingNotice(UUID tenant, UUID order, NoticeKind kind) {
        scope(tenant);
        return jdbc.query("""
                SELECT customer_email, COALESCE(cancellation_refund, total), currency
                FROM checkout_order o WHERE tenant_id = ? AND id = ? AND (
                    (? = 'CANCELLATION' AND status = 'CANCELLED' AND cancellation_sent_at IS NULL)
                    OR (? = 'REFUND' AND refund_sent_at IS NULL AND EXISTS (
                        SELECT 1 FROM refund_request r WHERE r.tenant_id = o.tenant_id
                        AND r.order_id = o.id AND r.completed_at IS NOT NULL)))
                """, (rs, i) -> new Notice(rs.getString(1), rs.getBigDecimal(2), rs.getString(3)),
                tenant, order, kind.name(), kind.name()).stream().findFirst();
    }

    @Transactional
    public void markNoticeDelivered(UUID tenant, UUID order, NoticeKind kind) {
        scope(tenant);
        if (kind == NoticeKind.CANCELLATION) {
            jdbc.update("""
                    UPDATE checkout_order SET cancellation_sent_at = clock_timestamp()
                    WHERE tenant_id = ? AND id = ? AND status = 'CANCELLED' AND cancellation_sent_at IS NULL
                    """, tenant, order);
        } else {
            jdbc.update("""
                    UPDATE checkout_order o SET refund_sent_at = clock_timestamp()
                    WHERE tenant_id = ? AND id = ? AND refund_sent_at IS NULL AND EXISTS (
                        SELECT 1 FROM refund_request r WHERE r.tenant_id = o.tenant_id
                        AND r.order_id = o.id AND r.completed_at IS NOT NULL)
                    """, tenant, order);
        }
    }

    record Schedule(String email, java.time.Instant startsAt, java.time.Instant endsAt) {}

    record Receipt(UUID id, String status, java.math.BigDecimal total, String currency,
                   java.time.Instant holdExpiresAt, List<IssuedTicket> tickets) {}
    record IssuedTicket(int position, String qrPayload) {}

    private void scope(UUID tenant) {
        jdbc.execute("SET LOCAL ROLE spotlock_order_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenant.toString());
    }
}
