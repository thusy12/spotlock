package dev.spotlock.booking.adapter.out.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import dev.spotlock.events.EventEnvelope;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
public class WaitlistStore {
    private final JdbcTemplate jdbc;
    private final PublicTenantScope scope;
    private final HoldStore holds;
    private final OutboxWriter outbox;

    WaitlistStore(JdbcTemplate jdbc, PublicTenantScope scope, HoldStore holds, OutboxWriter outbox) {
        this.jdbc = jdbc;
        this.scope = scope;
        this.holds = holds;
        this.outbox = outbox;
    }

    @Transactional
    public void join(String slug, UUID slot, int quantity, String address, String key) {
        UUID tenant = tenant(slug);
        String email = address.toLowerCase(Locale.ROOT);
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", tenant + ":waitlist:" + key);
        var prior = jdbc.query("""
                SELECT slot_id = ? AND quantity = ? AND email = ? FROM waitlist_entry
                WHERE tenant_id = ? AND request_key = ?
                """, (rs, i) -> rs.getBoolean(1), slot, quantity, email, tenant, key);
        if (!prior.isEmpty()) {
            if (!prior.getFirst()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Request key already used.");
            }
            return;
        }
        var session = session(tenant, slot);
        if (session.remaining() != 0 || quantity > session.limit()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Check availability and group size.");
        }
        UUID id = UUID.randomUUID();
        int inserted = jdbc.update("""
                INSERT INTO waitlist_entry (tenant_id, id, slot_id, quantity, email, request_key)
                VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                """, tenant, id, slot, quantity, email, key);
        if (inserted == 1) {
            publish(tenant, slot, id, "waitlist.joined", Map.of("entryId", id, "slotId", slot, "quantity", quantity));
        }
    }

    // All joins and capacity changes serialize on the slot. Skip groups that cannot fit, never split one.
    void offerAvailable(UUID tenant, UUID slot) {
        var session = availableSession(tenant, slot);
        if (session.isEmpty()) {
            return;
        }
        var info = session.getFirst();
        int remaining = info.remaining();
        while (remaining > 0) {
            var candidates = jdbc.query("""
                    SELECT id, quantity, email FROM waitlist_entry
                    WHERE tenant_id = ? AND slot_id = ? AND status = 'WAITING' AND quantity <= ?
                    ORDER BY approved_rank NULLS LAST, position_id LIMIT 1 FOR UPDATE
                    """, (rs, i) -> new Candidate(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3)),
                    tenant, slot, Math.min(remaining, info.limit()));
            if (candidates.isEmpty()) {
                return;
            }
            var next = candidates.getFirst();
            UUID token = UUID.randomUUID();
            var expiry = jdbc.queryForObject("""
                    UPDATE waitlist_entry SET status = 'OFFERED', offer_token = ?,
                        expires_at = LEAST(clock_timestamp() + interval '2 hours', ?)
                    WHERE tenant_id = ? AND id = ? RETURNING expires_at
                    """, OffsetDateTime.class, token, info.deadline(), tenant, next.id());
            jdbc.update("UPDATE slot SET held = held + ?, version = version + 1 WHERE tenant_id = ? AND id = ?",
                    next.quantity(), tenant, slot);
            publish(tenant, slot, next.id(), "waitlist.offer-created",
                    new Invitation(next.id(), next.id(), slot, info.offering(), info.slug(), next.quantity(),
                            next.email(), expiry.toInstant(), token));
            remaining -= next.quantity();
        }
    }

    @Transactional
    public Offer preview(String slug, UUID id, UUID token) {
        UUID tenant = tenant(slug);
        var entry = lockOffer(tenant, id, token);
        var info = session(tenant, entry.slot());
        return new Offer(entry.slot(), info.offering(), info.startsAt().toInstant(), info.endsAt().toInstant(),
                info.zone(), entry.quantity(), entry.expiresAt().toInstant(), entry.hold() != null);
    }

    @Transactional
    public HoldStore.Hold accept(String slug, UUID id, UUID token) {
        UUID tenant = tenant(slug);
        var entry = lockOffer(tenant, id, token);
        if (entry.hold() != null) {
            return jdbc.queryForObject("""
                    SELECT expires_at FROM booking_hold WHERE tenant_id = ? AND id = ?
                    """, (rs, i) -> new HoldStore.Hold(entry.hold(), entry.slot(), entry.quantity(),
                    rs.getObject(1, OffsetDateTime.class).toInstant()), tenant, entry.hold());
        }
        var info = session(tenant, entry.slot());
        var expiry = jdbc.query("""
                SELECT LEAST(clock_timestamp() + interval '8 minutes', starts_at) FROM slot
                WHERE tenant_id = ? AND id = ? AND clock_timestamp() < ?
                """, (rs, i) -> rs.getObject(1, OffsetDateTime.class), tenant, entry.slot(), entry.expiresAt());
        if (expiry.isEmpty() || entry.quantity() > info.limit()) {
            throw expired();
        }
        // The offer already counts toward held. Create the checkout hold without incrementing it again.
        var hold = holds.recordHold(tenant, entry.slot(), entry.quantity(), UUID.randomUUID().toString(), expiry.getFirst());
        jdbc.update("""
                UPDATE waitlist_entry SET status = 'ACCEPTED', hold_id = ? WHERE tenant_id = ? AND id = ?
                """, hold.holdId(), tenant, id);
        publish(tenant, entry.slot(), id, "waitlist.offer-accepted", Map.of("offerId", id, "holdId", hold.holdId()));
        return hold;
    }

    private Entry lockOffer(UUID tenant, UUID id, UUID token) {
        var entry = jdbc.query("""
                SELECT slot_id, quantity, expires_at, hold_id, status = 'OFFERED' AND expires_at > clock_timestamp()
                FROM waitlist_entry WHERE tenant_id = ? AND id = ? AND offer_token = ? FOR UPDATE
                """, (rs, i) -> new Entry(rs.getObject(1, UUID.class), rs.getInt(2),
                rs.getObject(3, OffsetDateTime.class), rs.getObject(4, UUID.class), rs.getBoolean(5)),
                tenant, id, token).stream().findFirst().orElseThrow(WaitlistStore::missing);
        if (entry.hold() == null && !entry.active()) {
            throw expired();
        }
        return entry;
    }

    @Transactional(readOnly = true)
    public List<Key> due() {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_scheduler");
        return jdbc.query("""
                SELECT tenant_id, id FROM waitlist_entry WHERE status = 'OFFERED' AND expires_at <= statement_timestamp()
                ORDER BY expires_at, tenant_id, id LIMIT 100
                """, (rs, i) -> new Key(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)));
    }

    @Transactional
    public boolean expire(Key key) {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, key.tenant().toString());
        var entries = jdbc.query("""
                SELECT slot_id, quantity FROM waitlist_entry WHERE tenant_id = ? AND id = ?
                    AND status = 'OFFERED' AND expires_at <= clock_timestamp() FOR UPDATE SKIP LOCKED
                """, (rs, i) -> new Release(rs.getObject(1, UUID.class), rs.getInt(2)), key.tenant(), key.id());
        if (entries.isEmpty()) {
            return false;
        }
        var release = entries.getFirst();
        jdbc.update("UPDATE waitlist_entry SET status = 'EXPIRED' WHERE tenant_id = ? AND id = ?", key.tenant(), key.id());
        if (jdbc.update("""
                UPDATE slot SET held = held - ?, version = version + 1
                WHERE tenant_id = ? AND id = ? AND held >= ?
                """, release.quantity(), key.tenant(), release.slot(), release.quantity()) != 1) {
            throw new IllegalStateException("Missing capacity for waitlist offer");
        }
        publish(key.tenant(), release.slot(), key.id(), "waitlist.offer-expired", Map.of("offerId", key.id()));
        offerAvailable(key.tenant(), release.slot());
        return true;
    }

    private UUID tenant(String slug) {
        return scope.resolveWithinTransaction(slug).orElseThrow(WaitlistStore::missing);
    }

    private Session session(UUID tenant, UUID slot) {
        return availableSession(tenant, slot).stream().findFirst().orElseThrow(WaitlistStore::missing);
    }

    private List<Session> availableSession(UUID tenant, UUID slot) {
        return jdbc.query("""
                SELECT t.slug, o.id, s.starts_at, s.ends_at, v.time_zone, s.capacity - s.held - s.sold,
                       LEAST(o.max_per_order, s.capacity), LEAST(s.starts_at, o.booking_closes_at)
                FROM slot s JOIN offering o ON o.tenant_id = s.tenant_id AND o.id = s.offering_id
                JOIN tenant t ON t.id = s.tenant_id AND t.status = 'ACTIVE'
                JOIN venue v ON v.tenant_id = o.tenant_id AND v.id = o.venue_id
                WHERE s.tenant_id = ? AND s.id = ? AND s.status = 'OPEN' AND o.status = 'PUBLISHED' AND o.type <> 'SEATED_EVENT'
                    AND (o.sale_id IS NULL OR o.sale_ends_at <= clock_timestamp())
                    AND s.starts_at > clock_timestamp()
                    AND (o.booking_opens_at IS NULL OR o.booking_opens_at <= clock_timestamp())
                    AND (o.booking_closes_at IS NULL OR o.booking_closes_at > clock_timestamp())
                FOR UPDATE OF s
                """, (rs, i) -> new Session(rs.getString(1), rs.getObject(2, UUID.class),
                rs.getObject(3, OffsetDateTime.class), rs.getObject(4, OffsetDateTime.class), rs.getString(5),
                rs.getInt(6), rs.getInt(7), rs.getObject(8, OffsetDateTime.class)), tenant, slot);
    }

    private void publish(UUID tenant, UUID slot, UUID id, String type, Object payload) {
        outbox.append("booking.waitlist", slot.toString(), new EventEnvelope<>(UUID.randomUUID(), type, 1,
                Instant.now(), tenant, id.toString(), payload));
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Session or offer not found.");
    }

    private static ResponseStatusException expired() {
        return new ResponseStatusException(HttpStatus.GONE, "This offer is no longer available.");
    }

    public record Key(UUID tenant, UUID id) {}
    public record Offer(UUID slotId, UUID offeringId, Instant startsAt, Instant endsAt, String timeZone,
                        int quantity, Instant expiresAt, boolean accepted) {}
    private record Session(String slug, UUID offering, OffsetDateTime startsAt, OffsetDateTime endsAt,
                           String zone, int remaining, int limit, OffsetDateTime deadline) {}
    private record Candidate(UUID id, int quantity, String email) {}
    private record Entry(UUID slot, int quantity, OffsetDateTime expiresAt, UUID hold, boolean active) {}
    private record Release(UUID slot, int quantity) {}
    private record Invitation(UUID offerId, UUID entryId, UUID slotId, UUID offeringId, String tenantSlug,
                              int quantity, String email, Instant expiresAt, UUID token) {}
}
