package dev.spotlock.booking.adapter.out.persistence;

import java.time.Instant;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import dev.spotlock.events.EventEnvelope;

@Repository
class OutboxWriter {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    OutboxWriter(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // Read the slot version after the inventory update, while this transaction owns the slot lock.
    @Transactional(propagation = Propagation.MANDATORY)
    public void seatChanged(UUID tenant, UUID slot, UUID hold) {
        var changes = jdbc.query("""
                SELECT t.slug, h.seat_id, s.version,
                    CASE h.status WHEN 'ACTIVE' THEN 'HELD' WHEN 'CONVERTED' THEN 'SOLD' ELSE 'AVAILABLE' END
                FROM booking_hold h JOIN slot s ON s.tenant_id = h.tenant_id AND s.id = h.slot_id
                JOIN tenant t ON t.id = h.tenant_id
                WHERE h.tenant_id = ? AND h.slot_id = ? AND h.id = ? AND h.seat_id IS NOT NULL
                """, (rs, i) -> new SeatChange(rs.getString(1), slot, rs.getString(2), rs.getLong(3), rs.getString(4)),
                tenant, slot, hold);
        changes.forEach(change -> append("booking.slots", slot.toString(), new EventEnvelope<>(
                UUID.randomUUID(), "seat.state-changed", 1, Instant.now(), tenant, hold.toString(), change)));
    }

    record SeatChange(String slug, UUID slotId, String seatId, long version, String state) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(String topic, String key, EventEnvelope<?> event) {
        jdbc.update("""
                INSERT INTO booking_outbox (event_id, tenant_id, topic, message_key, body)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb))
                """, event.eventId(), event.tenantId(), topic, key, body(event));
    }

    String body(EventEnvelope<?> event) {
        return json.writeValueAsString(event);
    }
}
