package dev.spotlock.booking.adapter.out.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import dev.spotlock.events.EventEnvelope;
import dev.spotlock.events.HoldCreated;
import dev.spotlock.events.HoldExpired;
import dev.spotlock.events.OrderConfirmed;

@Repository
public class HoldLifecycle {
    private final JdbcTemplate jdbc;
    private final OutboxWriter outbox;
    private final WaitlistStore waitlist;

    private final SeatClaims claims;

    HoldLifecycle(JdbcTemplate jdbc, OutboxWriter outbox, WaitlistStore waitlist, SeatClaims claims) {
        this.claims = claims;
        this.waitlist = waitlist;
        this.jdbc = jdbc;
        this.outbox = outbox;
    }

    @Transactional(readOnly = true)
    public List<Key> due() {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_scheduler");
        return jdbc.query("""
                SELECT tenant_id, id FROM booking_hold
                WHERE status = 'ACTIVE' AND expires_at <= statement_timestamp()
                ORDER BY expires_at, tenant_id, id LIMIT 100
                """, (row, index) -> new Key(row.getObject(1, UUID.class), row.getObject(2, UUID.class)));
    }

    @Transactional
    public boolean convert(UUID eventId, UUID tenant, OrderConfirmed order) {
        return transition(eventId, tenant, order, true);
    }

    @Transactional
    public boolean release(UUID eventId, UUID tenant, OrderConfirmed order) {
        return transition(eventId, tenant, order, false);
    }

    // Only a converted hold can release sold spots. Replayed events update zero rows.
    @Transactional
    public boolean cancelSale(UUID tenant, OrderConfirmed order) {
        scope(tenant);
        if (jdbc.update("""
                UPDATE booking_hold SET status = 'RELEASED', version = version + 1
                WHERE tenant_id = ? AND id = ? AND slot_id = ? AND quantity = ? AND status = 'CONVERTED'
                """, tenant, order.holdId(), order.slotId(), order.quantity()) == 0) {
            return false;
        }
        if (jdbc.update("""
                UPDATE slot SET sold = sold - ?, version = version + 1
                WHERE tenant_id = ? AND id = ? AND sold >= ?
                """, order.quantity(), tenant, order.slotId(), order.quantity()) != 1) {
            throw new IllegalStateException("Slot capacity disagrees with the converted hold");
        }
        outbox.seatChanged(tenant, order.slotId(), order.holdId());
        waitlist.offerAvailable(tenant, order.slotId());
        return true;
    }

    private boolean transition(UUID eventId, UUID tenant, OrderConfirmed order, boolean sale) {
        scope(tenant);
        if (jdbc.update("""
                INSERT INTO processed_order_event (tenant_id, event_id)
                SELECT tenant_id, ? FROM booking_hold
                WHERE tenant_id = ? AND id = ? AND slot_id = ? AND quantity = ?
                ON CONFLICT DO NOTHING
                """, eventId, tenant, order.holdId(), order.slotId(), order.quantity()) == 0) {
            return false;
        }
        var current = jdbc.query("""
                SELECT version, seat_id FROM booking_hold WHERE tenant_id = ? AND id = ? AND status = 'ACTIVE'
                """, (rs, i) -> new Revision(rs.getLong(1), rs.getString(2)), tenant, order.holdId());
        if (current.isEmpty()) {
            return false;
        }
        var revision = current.getFirst();
        int changed = jdbc.update("""
                UPDATE booking_hold SET status = ?, version = version + 1
                WHERE tenant_id = ? AND id = ? AND slot_id = ? AND quantity = ?
                    AND version = ? AND status = 'ACTIVE' AND expires_at > clock_timestamp()
                """, sale ? "CONVERTED" : "RELEASED", tenant, order.holdId(), order.slotId(), order.quantity(), revision.version());
        if (changed == 0) {
            return false;
        }
        if (revision.seat() != null) {
            claims.releaseOnCommit(tenant, order.slotId(), revision.seat(), order.holdId());
        }
        moveCapacity(tenant, order.slotId(), order.quantity(), sale ? order.quantity() : 0);
        if (revision.seat() != null) {
            outbox.seatChanged(tenant, order.slotId(), order.holdId());
        }
        outbox.append(HoldCreated.TOPIC, order.slotId().toString(), new EventEnvelope<>(UUID.randomUUID(),
                sale ? "hold.converted" : "hold.released", 1, Instant.now(), tenant, order.orderId().toString(), order));
        return true;
    }

    private record Revision(long version, String seat) {}

    @Transactional
    public boolean expire(Key key) {
        scope(key.tenantId());
        var expired = jdbc.query("""
                WITH due AS (
                    SELECT tenant_id, id FROM booking_hold
                    WHERE tenant_id = ? AND id = ? AND status = 'ACTIVE' AND expires_at <= clock_timestamp()
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE booking_hold h SET status = 'EXPIRED', version = h.version + 1 FROM due
                WHERE h.tenant_id = due.tenant_id AND h.id = due.id
                RETURNING h.slot_id, h.quantity, h.expires_at, h.seat_id
                """, (row, index) -> {
                    String seat = row.getString(4);
                    if (seat != null) {
                        claims.releaseOnCommit(key.tenantId(), row.getObject(1, UUID.class), seat, key.holdId());
                    }
                    return new HoldExpired(key.holdId(), row.getObject(1, UUID.class),
                            row.getInt(2), row.getObject(3, OffsetDateTime.class).toInstant());
                }, key.tenantId(), key.holdId());
        if (expired.isEmpty()) {
            return false;
        }
        var hold = expired.getFirst();
        moveCapacity(key.tenantId(), hold.slotId(), hold.quantity(), 0);
        outbox.seatChanged(key.tenantId(), hold.slotId(), key.holdId());
        outbox.append(HoldCreated.TOPIC, hold.slotId().toString(), new EventEnvelope<>(
                UUID.randomUUID(), HoldExpired.TYPE, HoldExpired.VERSION, Instant.now(),
                key.tenantId(), key.holdId().toString(), hold));
        return true;
    }

    private void moveCapacity(UUID tenant, UUID slot, int quantity, int sold) {
        if (jdbc.update("""
                UPDATE slot SET held = held - ?, sold = sold + ?, version = version + 1
                WHERE tenant_id = ? AND id = ? AND held >= ?
                """, quantity, sold, tenant, slot, quantity) != 1) {
            throw new IllegalStateException("Slot capacity disagrees with the active hold");
        }
        if (sold == 0) {
            waitlist.offerAvailable(tenant, slot);
        }
    }

    private void scope(UUID tenant) {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenant.toString());
    }

    public record Key(UUID tenantId, UUID holdId) {}
}
