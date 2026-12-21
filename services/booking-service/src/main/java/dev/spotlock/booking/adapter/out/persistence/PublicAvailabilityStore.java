package dev.spotlock.booking.adapter.out.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(readOnly = true)
public class PublicAvailabilityStore {
    private static final TypeReference<List<OfferingStore.PriceTier>> PRICES = new TypeReference<>() {};
    private final JsonMapper json;
    private final JdbcTemplate jdbc;

    private final PublicTenantScope tenantScope;

    PublicAvailabilityStore(JdbcTemplate jdbc, PublicTenantScope tenantScope, JsonMapper json) {
        this.json = json;
        this.jdbc = jdbc;
        this.tenantScope = tenantScope;
    }

    public Optional<List<PublishedOffering>> publishedOfferings(String slug) {
        return tenantScope.resolveWithinTransaction(slug).map(tenantId -> jdbc.query("""
                SELECT id, name, description, type, duration_minutes, price_tiers
                FROM offering WHERE tenant_id = ? AND status = 'PUBLISHED'
                ORDER BY name, id
                """, (row, index) -> new PublishedOffering(row.getObject("id", UUID.class),
                row.getString("name"), row.getString("description"), row.getString("type"),
                row.getInt("duration_minutes"), json.readValue(row.getString("price_tiers"), PRICES)), tenantId));
    }

    public Optional<SeatMap> seats(String slug, UUID slot) {
        return tenantScope.resolveWithinTransaction(slug).flatMap(tenant -> jdbc.query("""
                SELECT s.version, item->>'id', item->>'section', item->>'row', item->>'number',
                       item->>'zone', item->>'accessible',
                       CASE h.status WHEN 'ACTIVE' THEN 'HELD' WHEN 'CONVERTED' THEN 'SOLD' ELSE 'AVAILABLE' END
                FROM slot s JOIN offering o ON o.tenant_id = s.tenant_id AND o.id = s.offering_id
                CROSS JOIN LATERAL jsonb_array_elements(o.seat_map) WITH ORDINALITY AS layout(item, position)
                LEFT JOIN booking_hold h ON h.tenant_id = s.tenant_id AND h.slot_id = s.id
                    AND h.seat_id = item->>'id' AND h.status IN ('ACTIVE', 'CONVERTED')
                WHERE s.tenant_id = ? AND s.id = ? AND s.status = 'OPEN' AND s.starts_at > clock_timestamp()
                    AND o.type = 'SEATED_EVENT' AND o.status = 'PUBLISHED'
                ORDER BY layout.position
                """, rows -> {
            if (!rows.next()) {
                return Optional.<SeatMap>empty();
            }
            long version = rows.getLong(1);
            var seats = new ArrayList<SeatStatus>();
            do {
                seats.add(new SeatStatus(rows.getString(2), rows.getString(3), rows.getString(4), rows.getInt(5),
                        rows.getString(6), rows.getBoolean(7), rows.getString(8)));
            } while (rows.next());
            return Optional.of(new SeatMap(version, seats));
        }, tenant, slot));
    }

    public record SeatMap(long version, List<SeatStatus> seats) {}
    public record SeatStatus(String id, String section, String row, int number, String zone,
                             boolean accessible, String state) {}

    public Optional<Availability> availability(String slug, UUID offeringId, Instant from, Instant to, Instant now) {
        return tenantScope.resolveWithinTransaction(slug).flatMap(tenantId -> jdbc.query("""
                SELECT v.time_zone, CASE WHEN o.sale_ends_at > clock_timestamp() THEN o.sale_id END AS sale_id,
                       s.id AS slot_id, s.starts_at, s.ends_at,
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
            UUID sale = rows.getObject("sale_id", UUID.class);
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
            return Optional.of(new Availability(offeringId, timeZone, List.copyOf(slots), sale));
        }, from.atOffset(ZoneOffset.UTC), to.atOffset(ZoneOffset.UTC), now.atOffset(ZoneOffset.UTC),
                tenantId, offeringId));
    }

    public record PublishedOffering(UUID id, String name, String description, String type, int durationMinutes,
                                    List<OfferingStore.PriceTier> priceTiers) {}

    public record Availability(UUID offeringId, String timeZone, List<AvailableSlot> slots, UUID saleId) {}

    public record AvailableSlot(UUID slotId, Instant startsAt, Instant endsAt, int remainingCapacity) {}
}
