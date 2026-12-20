package dev.spotlock.order.messaging;

import java.time.Instant;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import dev.spotlock.events.EventEnvelope;
import dev.spotlock.events.OrderConfirmed;

@Component
public class OrderEvents {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    OrderEvents(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void confirmed(UUID tenant, UUID order) {
        append(tenant, order, OrderConfirmed.TYPE);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void resend(UUID tenant, UUID order) {
        append(tenant, order, "order.confirmation.resend");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void reminder(UUID tenant, UUID order) {
        append(tenant, order, "order.reminder");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void cancelled(UUID tenant, UUID order) {
        append(tenant, order, "order.cancelled");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void refunded(UUID tenant, UUID order) {
        append(tenant, order, "order.refunded");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void failed(UUID tenant, UUID order) {
        append(tenant, order, "order.failed");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void checkedIn(UUID tenant, UUID order, UUID ticket, UUID slot, Instant scannedAt, String door) {
        var payload = java.util.Map.of("orderId", order, "ticketId", ticket, "slotId", slot, "scannedAt", scannedAt,
                "door", door, "result", "VALID");
        var event = new EventEnvelope<>(UUID.randomUUID(), "ticket.checked-in", 1, Instant.now(),
                tenant, ticket.toString(), payload);
        save(event, "tickets", slot);
    }

    private void append(UUID tenant, UUID order, String type) {
        var payload = jdbc.queryForObject("""
                SELECT hold_id, slot_id, starts_at, ends_at,
                       (SELECT sum((line->>'quantity')::integer) FROM jsonb_array_elements(tier_snapshot) line)
                FROM checkout_order WHERE tenant_id = ? AND id = ?
                """, (row, index) -> new OrderConfirmed(order, row.getObject(1, UUID.class),
                row.getObject(2, UUID.class), row.getInt(5), instant(row.getTimestamp(3)),
                instant(row.getTimestamp(4))), tenant, order);
        if (payload.quantity() <= 0) {
            throw new IllegalStateException("Order has no held quantity");
        }
        var event = new EventEnvelope<>(UUID.randomUUID(), type, OrderConfirmed.VERSION,
                Instant.now(), tenant, order.toString(), payload);
        save(event, OrderConfirmed.TOPIC, order);
    }

    private static Instant instant(java.sql.Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private void save(EventEnvelope<?> event, String topic, UUID key) {
        jdbc.update("""
                INSERT INTO order_outbox (event_id, tenant_id, topic, message_key, body)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb))
                """, event.eventId(), event.tenantId(), topic, key.toString(), json.writeValueAsString(event));
    }
}
