package dev.spotlock.booking.adapter.out.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import dev.spotlock.events.EventEnvelope;
import dev.spotlock.events.HoldCreated;

@Repository
public class HoldStore {
    private final JdbcTemplate jdbc;
    private final PublicTenantScope tenantScope;
    private final OutboxWriter outbox;

    HoldStore(JdbcTemplate jdbc, PublicTenantScope tenantScope, OutboxWriter outbox) {
        this.jdbc = jdbc;
        this.tenantScope = tenantScope;
        this.outbox = outbox;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Hold reserve(String slug, UUID slotId, int quantity, String idempotencyKey) {
        UUID tenantId = tenantScope.resolveWithinTransaction(slug)
                .orElseThrow(() -> new Rejected(Reason.SLOT_NOT_FOUND));

        // The transaction lock serializes retries for a given business and key.
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", tenantId + ":" + idempotencyKey);
        var existing = jdbc.query("""
                SELECT id, slot_id, quantity, expires_at FROM booking_hold
                WHERE tenant_id = ? AND idempotency_key = ?
                """, (row, index) -> new Hold(row.getObject("id", UUID.class), row.getObject("slot_id", UUID.class),
                row.getInt("quantity"), row.getObject("expires_at", OffsetDateTime.class).toInstant()),
                tenantId, idempotencyKey);
        if (!existing.isEmpty()) {
            Hold hold = existing.getFirst();
            if (!hold.slotId().equals(slotId) || hold.quantity() != quantity) {
                throw new Rejected(Reason.KEY_REUSED);
            }
            return hold;
        }

        var expiry = jdbc.query("""
                UPDATE slot s SET held = s.held + ?, version = s.version + 1
                FROM offering o
                WHERE s.tenant_id = ? AND s.id = ?
                    AND o.tenant_id = s.tenant_id AND o.id = s.offering_id AND o.status = 'PUBLISHED'
                    AND s.status = 'OPEN' AND s.starts_at > clock_timestamp()
                    AND (o.booking_opens_at IS NULL OR o.booking_opens_at <= clock_timestamp())
                    AND (o.booking_closes_at IS NULL OR o.booking_closes_at > clock_timestamp())
                    AND ? <= o.max_per_order AND ? <= s.capacity - s.sold - s.held
                RETURNING LEAST(clock_timestamp() + interval '8 minutes', s.starts_at) AS expires_at
                """, (row, index) -> row.getObject("expires_at", OffsetDateTime.class),
                quantity, tenantId, slotId, quantity, quantity);
        if (expiry.isEmpty()) {
            boolean visible = Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM slot s JOIN offering o ON o.tenant_id = s.tenant_id AND o.id = s.offering_id
                        WHERE s.tenant_id = ? AND s.id = ? AND o.status = 'PUBLISHED'
                    )
                    """, Boolean.class, tenantId, slotId));
            throw new Rejected(visible ? Reason.SLOT_UNAVAILABLE : Reason.SLOT_NOT_FOUND);
        }

        return recordHold(tenantId, slotId, quantity, idempotencyKey, expiry.getFirst());
    }

    // Caller has already reserved this quantity in slot.held in the same transaction.
    Hold recordHold(UUID tenantId, UUID slotId, int quantity, String idempotencyKey, OffsetDateTime expiresAt) {
        UUID holdId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO booking_hold (tenant_id, id, slot_id, quantity, idempotency_key, expires_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, tenantId, holdId, slotId, quantity, idempotencyKey, expiresAt);
        var payload = new HoldCreated(holdId, slotId, quantity, List.of(), expiresAt.toInstant());
        outbox.append(HoldCreated.TOPIC, slotId.toString(), new EventEnvelope<>(
                UUID.randomUUID(), HoldCreated.TYPE, HoldCreated.VERSION, Instant.now(),
                tenantId, holdId.toString(), payload));
        return new Hold(holdId, slotId, quantity, expiresAt.toInstant());
    }

    public enum Reason { SLOT_NOT_FOUND, SLOT_UNAVAILABLE, KEY_REUSED }

    public static final class Rejected extends RuntimeException {
        private final Reason reason;

        Rejected(Reason reason) {
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }

    public record Hold(UUID holdId, UUID slotId, int quantity, Instant expiresAt) {}
}
