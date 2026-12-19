package dev.spotlock.booking.adapter.out.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class NotificationStore {
    private final JdbcTemplate jdbc;

    NotificationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Optional<Session> session(UUID tenant, UUID slot) {
        scope(tenant);
        return jdbc.query("""
                SELECT t.name, t.email_colour, t.email_logo_url, o.name, s.starts_at, v.time_zone
                FROM tenant t JOIN slot s ON s.tenant_id = t.id
                JOIN offering o ON o.tenant_id = t.id AND o.id = s.offering_id
                JOIN venue v ON v.tenant_id = t.id AND v.id = o.venue_id
                WHERE t.id = ? AND s.id = ?
                """, (rs, i) -> new Session(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getObject(5, OffsetDateTime.class).toInstant(), rs.getString(6)), tenant, slot).stream().findFirst();
    }

    @Transactional(readOnly = true)
    public Optional<Offer> pending(UUID tenant, UUID id) {
        scope(tenant);
        return jdbc.query("""
                SELECT e.email, t.slug, s.offering_id, e.slot_id, e.quantity, e.expires_at, e.offer_token
                FROM waitlist_entry e JOIN tenant t ON t.id = e.tenant_id
                JOIN slot s ON s.tenant_id = e.tenant_id AND s.id = e.slot_id
                WHERE e.tenant_id = ? AND e.id = ? AND e.status = 'OFFERED' AND e.offer_sent_at IS NULL
                    AND e.expires_at > clock_timestamp() AND t.status = 'ACTIVE' AND s.status = 'OPEN'
                """, (rs, i) -> new Offer(rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class), rs.getInt(5), rs.getObject(6, OffsetDateTime.class).toInstant(),
                rs.getObject(7, UUID.class)), tenant, id).stream().findFirst();
    }

    @Transactional
    public void delivered(UUID tenant, UUID id) {
        scope(tenant);
        jdbc.update("""
                UPDATE waitlist_entry SET offer_sent_at = clock_timestamp()
                WHERE tenant_id = ? AND id = ? AND status = 'OFFERED' AND offer_sent_at IS NULL
                """, tenant, id);
    }

    private void scope(UUID tenant) {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenant.toString());
    }

    public record Session(String business, String colour, String logo, String activity, Instant startsAt, String zone) {}
    public record Offer(String email, String slug, UUID offeringId, UUID slotId, int quantity, Instant expiresAt, UUID token) {}
}
