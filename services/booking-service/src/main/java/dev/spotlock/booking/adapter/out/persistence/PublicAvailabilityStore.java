package dev.spotlock.booking.adapter.out.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(readOnly = true)
public class PublicAvailabilityStore {
    private final JdbcTemplate jdbc;

    public PublicAvailabilityStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<List<PublishedOffering>> publishedOfferings(String slug) {
        return scope(slug).map(tenantId -> jdbc.query("""
                SELECT id, name, description, type, duration_minutes
                FROM offering WHERE tenant_id = ? AND status = 'PUBLISHED'
                ORDER BY name, id
                """, (row, index) -> new PublishedOffering(row.getObject("id", UUID.class),
                row.getString("name"), row.getString("description"), row.getString("type"),
                row.getInt("duration_minutes")), tenantId));
    }

    public Optional<Availability> availability(String slug, UUID offeringId, Instant from, Instant to, Instant now) {
        return scope(slug).flatMap(tenantId -> jdbc.query("""
                SELECT v.time_zone, s.id AS slot_id, s.starts_at, s.ends_at,
                       s.capacity - s.held - s.sold AS remaining_capacity
                FROM offering o
                JOIN tenant t ON t.id = o.tenant_id AND t.status = 'ACTIVE'
                JOIN venue v ON v.tenant_id = o.tenant_id AND v.id = o.venue_id
                LEFT JOIN slot s ON s.tenant_id = o.tenant_id AND s.offering_id = o.id
                    AND s.starts_at >= ? AND s.starts_at < ? AND s.starts_at > ? AND s.status = 'OPEN'
                WHERE o.tenant_id = ? AND o.id = ? AND o.status = 'PUBLISHED'
                ORDER BY s.starts_at
                """, rows -> {
            if (!rows.next()) {
                return Optional.empty();
            }

            String timeZone = rows.getString("time_zone");
            var slots = new ArrayList<AvailableSlot>();
            do {
                UUID slotId = rows.getObject("slot_id", UUID.class);
                if (slotId != null) {
                    slots.add(new AvailableSlot(slotId,
                            rows.getObject("starts_at", OffsetDateTime.class).toInstant(),
                            rows.getObject("ends_at", OffsetDateTime.class).toInstant(),
                            rows.getInt("remaining_capacity")));
                }
            } while (rows.next());
            return Optional.of(new Availability(offeringId, timeZone, List.copyOf(slots)));
        }, from.atOffset(ZoneOffset.UTC), to.atOffset(ZoneOffset.UTC), now.atOffset(ZoneOffset.UTC),
                tenantId, offeringId));
    }

    private Optional<UUID> scope(String slug) {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_public_lookup");
        var tenantId = jdbc.query("SELECT id FROM tenant WHERE slug = ? AND status = 'ACTIVE'",
                (row, index) -> row.getObject("id", UUID.class), slug).stream().findFirst();
        if (tenantId.isPresent()) {
            jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
            jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class,
                    tenantId.get().toString());
        }
        return tenantId;
    }

    public record PublishedOffering(UUID id, String name, String description, String type, int durationMinutes) {}

    public record Availability(UUID offeringId, String timeZone, List<AvailableSlot> slots) {}

    public record AvailableSlot(UUID slotId, Instant startsAt, Instant endsAt, int remainingCapacity) {}
}
