package dev.spotlock.booking.adapter.out.persistence;

import java.time.Duration;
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

    private final SeatClaims claims;
    private final AdmissionCheck admissions;

    HoldStore(JdbcTemplate jdbc, PublicTenantScope tenantScope, OutboxWriter outbox, SeatClaims claims, AdmissionCheck admissions) {
        this.admissions = admissions;
        this.claims = claims;
        this.jdbc = jdbc;
        this.tenantScope = tenantScope;
        this.outbox = outbox;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Hold reserve(String slug, UUID slotId, int quantity, String idempotencyKey) {
        return reserve(slug, slotId, quantity, idempotencyKey, null, null, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Hold reserveSeat(String slug, UUID slotId, String seatId, String idempotencyKey) {
        return reserve(slug, slotId, 1, idempotencyKey, seatId, null, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Hold reserve(String slug, UUID slotId, int quantity, String idempotencyKey, String seatId,
                        UUID sale, String pass) {
        UUID tenantId = tenantScope.resolveWithinTransaction(slug)
                .orElseThrow(() -> new Rejected(Reason.SLOT_NOT_FOUND));

        var admission = admissions.verify(tenantId, slotId, quantity, sale, pass);
        // The transaction lock serializes retries for a given business and key.
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", tenantId + ":" + idempotencyKey);
        var existing = jdbc.query("""
                SELECT id, slot_id, quantity, expires_at, seat_id, admission_id FROM booking_hold
                WHERE tenant_id = ? AND idempotency_key = ? AND admission_id IS NOT DISTINCT FROM ?
                """, (row, index) -> new Hold(row.getObject("id", UUID.class), row.getObject("slot_id", UUID.class),
                row.getInt("quantity"), row.getObject("expires_at", OffsetDateTime.class).toInstant(),
                seats(row.getString("seat_id"))),
                tenantId, idempotencyKey, admission == null ? null : admission.visitor());
        if (!existing.isEmpty()) {
            Hold hold = existing.getFirst();
            if (!hold.slotId().equals(slotId) || hold.quantity() != quantity || !hold.seatIds().equals(seats(seatId))) {
                throw new Rejected(Reason.KEY_REUSED);
            }
            return hold;
        }

        UUID holdId = UUID.randomUUID();
        String zone = seatId == null ? null : claimSeat(tenantId, slotId, seatId, holdId);
        var expiry = jdbc.queryForObject("""
                SELECT LEAST(clock_timestamp() + interval '8 minutes', starts_at) FROM slot
                WHERE tenant_id = ? AND id = ?
                """, OffsetDateTime.class, tenantId, slotId);
        var hold = new Hold(holdId, slotId, quantity, expiry.toInstant(), seats(seatId));
        var event = created(tenantId, hold);
        // Every guest of a session contends for its slot row. One statement keeps that lock to a
        // single round trip before commit. An empty result or a taken seat rolls everything back.
        var recorded = jdbc.query("""
                WITH reserved AS (
                    UPDATE slot s SET held = s.held + ?, version = s.version + 1
                    FROM offering o
                    WHERE s.tenant_id = ? AND s.id = ?
                        AND o.tenant_id = s.tenant_id AND o.id = s.offering_id AND o.status = 'PUBLISHED'
                        AND (o.type = 'SEATED_EVENT') = ?
                        AND s.status = 'OPEN' AND s.starts_at > clock_timestamp()
                        AND (o.booking_opens_at IS NULL OR o.booking_opens_at <= clock_timestamp())
                        AND (o.booking_closes_at IS NULL OR o.booking_closes_at > clock_timestamp())
                        AND ? <= o.max_per_order AND ? <= s.capacity - s.sold - s.held
                    RETURNING s.tenant_id, s.id
                ), inserted AS (
                    INSERT INTO booking_hold (tenant_id, id, slot_id, quantity, idempotency_key, expires_at,
                                              seat_id, seat_zone, admission_id, sale_id)
                    SELECT tenant_id, CAST(? AS uuid), id, CAST(? AS integer), CAST(? AS text), CAST(? AS timestamptz),
                           CAST(? AS text), CAST(? AS text), CAST(? AS uuid), CAST(? AS uuid)
                    FROM reserved
                    ON CONFLICT DO NOTHING RETURNING tenant_id
                ), announced AS (
                    INSERT INTO booking_outbox (event_id, tenant_id, topic, message_key, body)
                    SELECT CAST(? AS uuid), tenant_id, CAST(? AS text), CAST(? AS text), CAST(? AS jsonb)
                    FROM inserted
                )
                SELECT EXISTS (SELECT 1 FROM inserted) FROM reserved
                """, (row, index) -> row.getBoolean(1),
                quantity, tenantId, slotId, seatId != null, quantity, quantity,
                holdId, quantity, idempotencyKey, expiry, seatId, zone,
                admission == null ? null : admission.visitor(), admission == null ? null : admission.sale(),
                event.eventId(), HoldCreated.TOPIC, slotId.toString(), outbox.body(event));
        if (recorded.isEmpty()) {
            boolean visible = Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM slot s JOIN offering o ON o.tenant_id = s.tenant_id AND o.id = s.offering_id
                        WHERE s.tenant_id = ? AND s.id = ? AND o.status = 'PUBLISHED'
                    )
                    """, Boolean.class, tenantId, slotId));
            throw new Rejected(visible ? Reason.SLOT_UNAVAILABLE : Reason.SLOT_NOT_FOUND);
        }
        if (!recorded.getFirst()) {
            throw new Rejected(Reason.SLOT_UNAVAILABLE);
        }
        if (seatId != null) {
            outbox.seatChanged(tenantId, slotId, holdId);
        }
        return hold;
    }

    private String claimSeat(UUID tenant, UUID slot, String seat, UUID hold) {
        var match = jdbc.query("""
                SELECT item->>'zone', LEAST(s.starts_at, clock_timestamp() + interval '8 minutes')
                FROM slot s JOIN offering o ON o.tenant_id = s.tenant_id AND o.id = s.offering_id
                CROSS JOIN LATERAL jsonb_array_elements(o.seat_map) item
                WHERE s.tenant_id = ? AND s.id = ? AND o.status = 'PUBLISHED'
                  AND o.type = 'SEATED_EVENT' AND item->>'id' = ?
                """, (rs, i) -> new SeatMatch(rs.getString(1), rs.getObject(2, OffsetDateTime.class).toInstant()),
                tenant, slot, seat).stream().findFirst().orElseThrow(() -> new Rejected(Reason.SLOT_NOT_FOUND));
        claims.acquire(tenant, slot, seat, hold, Duration.between(Instant.now(), match.deadline()));
        return match.zone();
    }

    private record SeatMatch(String zone, Instant deadline) {}

    private static List<String> seats(String seat) {
        return seat == null ? List.of() : List.of(seat);
    }

    // Caller has already reserved this quantity in slot.held in the same transaction.
    Hold recordHold(UUID tenantId, UUID slotId, int quantity, String idempotencyKey, OffsetDateTime expiresAt) {
        var hold = new Hold(UUID.randomUUID(), slotId, quantity, expiresAt.toInstant());
        int inserted = jdbc.update("""
                INSERT INTO booking_hold (tenant_id, id, slot_id, quantity, idempotency_key, expires_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, tenantId, hold.holdId(), slotId, quantity, idempotencyKey, expiresAt);
        if (inserted == 0) {
            throw new Rejected(Reason.SLOT_UNAVAILABLE);
        }
        outbox.append(HoldCreated.TOPIC, slotId.toString(), created(tenantId, hold));
        return hold;
    }

    private static EventEnvelope<HoldCreated> created(UUID tenantId, Hold hold) {
        return new EventEnvelope<>(UUID.randomUUID(), HoldCreated.TYPE, HoldCreated.VERSION, Instant.now(),
                tenantId, hold.holdId().toString(), new HoldCreated(
                        hold.holdId(), hold.slotId(), hold.quantity(), hold.seatIds(), hold.expiresAt()));
    }

    public enum Reason { REDIS_UNAVAILABLE, SLOT_NOT_FOUND, SLOT_UNAVAILABLE, KEY_REUSED }

    public static final class Rejected extends RuntimeException {
        private final Reason reason;

        Rejected(Reason reason) {
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }

    public record Hold(UUID holdId, UUID slotId, int quantity, Instant expiresAt, List<String> seatIds) {
        Hold(UUID holdId, UUID slotId, int quantity, Instant expiresAt) {
            this(holdId, slotId, quantity, expiresAt, List.of());
        }
    }
}
