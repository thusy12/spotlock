package dev.spotlock.booking.adapter.out.persistence;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import dev.spotlock.booking.domain.Money;

@Repository
@Transactional
public class OfferingStore {
    private static final TypeReference<List<PriceTier>> PRICE_TIERS = new TypeReference<>() {};
    private static final TypeReference<List<Seat>> SEATS = new TypeReference<>() {};
    private static final String COLUMNS = """
            id, venue_id, type, name, description, duration_minutes, capacity, max_per_order, status,
            price_tiers, cancellation_policy, booking_opens_at, booking_closes_at, waitlist_enabled, seat_map
            """;

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public OfferingStore(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public List<Offering> list(UUID tenantId) {
        scope(tenantId);
        return jdbc.query("SELECT " + COLUMNS + " FROM offering WHERE tenant_id = ? ORDER BY name, id",
                this::read, tenantId);
    }

    public Optional<Offering> find(UUID tenantId, UUID id) {
        scope(tenantId);
        return jdbc.query("SELECT " + COLUMNS + " FROM offering WHERE tenant_id = ? AND id = ?",
                this::read, tenantId, id).stream().findFirst();
    }

    public Optional<Offering> create(UUID tenantId, Offering offering) {
        scope(tenantId);
        return jdbc.query("""
                INSERT INTO offering (tenant_id, id, venue_id, type, name, description, duration_minutes,
                    capacity, max_per_order, status, price_tiers, cancellation_policy,
                    booking_opens_at, booking_closes_at, waitlist_enabled, seat_map)
                SELECT v.tenant_id, ?, v.id, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?, CAST(? AS jsonb)
                FROM venue v WHERE v.tenant_id = ? AND v.id = ?
                RETURNING
                """ + COLUMNS, this::read,
                offering.id(), offering.type().name(), offering.name(), offering.description(),
                offering.durationMinutes(), offering.capacity(), offering.maxPerOrder(), offering.status().name(),
                json.writeValueAsString(offering.priceTiers()), offering.cancellationPolicy(),
                offering.bookingOpensAt(), offering.bookingClosesAt(), offering.waitlistEnabled(), seatMapJson(offering),
                tenantId, offering.venueId()).stream().findFirst();
    }

    public Optional<Offering> update(UUID tenantId, Offering offering) {
        scope(tenantId);
        findForUpdate(tenantId, offering.id()).ifPresent(previous -> {
            boolean seated = previous.type() == Type.SEATED_EVENT;
            if (seated != (offering.type() == Type.SEATED_EVENT)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Create a separate offering to change seating mode.");
            }
            if (seated && previous.status() != Status.DRAFT &&
                    (offering.status() == Status.DRAFT || !previous.seatMap().equals(offering.seatMap())
                    || !previous.venueId().equals(offering.venueId()) || !previous.priceTiers().equals(offering.priceTiers()))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Published seating and prices are fixed.");
            }
        });
        return jdbc.query("""
                UPDATE offering AS o SET venue_id = v.id, type = ?, name = ?, description = ?,
                    duration_minutes = ?, capacity = ?, max_per_order = ?, status = ?,
                    price_tiers = CAST(? AS jsonb), cancellation_policy = ?, booking_opens_at = ?,
                    booking_closes_at = ?, waitlist_enabled = ?, seat_map = CAST(? AS jsonb)
                FROM venue v
                WHERE o.tenant_id = ? AND o.id = ? AND v.tenant_id = o.tenant_id AND v.id = ?
                RETURNING o.*
                """, this::read,
                offering.type().name(), offering.name(), offering.description(), offering.durationMinutes(),
                offering.capacity(), offering.maxPerOrder(), offering.status().name(),
                json.writeValueAsString(offering.priceTiers()), offering.cancellationPolicy(),
                offering.bookingOpensAt(), offering.bookingClosesAt(), offering.waitlistEnabled(), seatMapJson(offering),
                tenantId, offering.id(), offering.venueId()).stream().findFirst();
    }

    private Optional<Offering> findForUpdate(UUID tenantId, UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM offering WHERE tenant_id = ? AND id = ? FOR UPDATE",
                this::read, tenantId, id).stream().findFirst();
    }

    public long soldForSale(UUID tenant, UUID sale) {
        scope(tenant);
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(quantity), 0) FROM booking_hold
                WHERE tenant_id = ? AND sale_id = ? AND status = 'CONVERTED'
                """, Long.class, tenant, sale);
    }

    public void configureSale(UUID tenant, UUID offering, UUID sale, long opensAt, boolean remove) {
        scope(tenant);
        if (remove) {
            jdbc.update("""
                    UPDATE offering SET sale_id = NULL, sale_ends_at = NULL
                    WHERE tenant_id = ? AND id = ? AND sale_id = ?
                    """, tenant, offering, sale);
            return;
        }
        int changed = jdbc.update("""
                UPDATE offering SET sale_id = ?, sale_ends_at = to_timestamp(? / 1000.0) + interval '24 hours'
                WHERE tenant_id = ? AND id = ? AND (sale_id IS NULL OR sale_id = ? OR sale_ends_at <= clock_timestamp())
                """, sale, opensAt, tenant, offering, sale);
        if (changed == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Could not activate this sale.");
        }
    }

    public boolean delete(UUID tenantId, UUID id) {
        scope(tenantId);
        return jdbc.update("DELETE FROM offering WHERE tenant_id = ? AND id = ?", tenantId, id) != 0;
    }

    private String seatMapJson(Offering offering) {
        return offering.seatMap() == null ? null : json.writeValueAsString(offering.seatMap());
    }

    private Offering read(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        return new Offering(row.getObject("id", UUID.class), row.getObject("venue_id", UUID.class),
                Type.valueOf(row.getString("type")), row.getString("name"), row.getString("description"),
                row.getInt("duration_minutes"), row.getInt("capacity"), row.getInt("max_per_order"),
                Status.valueOf(row.getString("status")), json.readValue(row.getString("price_tiers"), PRICE_TIERS),
                row.getString("cancellation_policy"), row.getObject("booking_opens_at", OffsetDateTime.class),
                row.getObject("booking_closes_at", OffsetDateTime.class), row.getBoolean("waitlist_enabled"),
                row.getString("seat_map") == null ? null : json.readValue(row.getString("seat_map"), SEATS));
    }

    private void scope(UUID tenantId) {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenantId.toString());
    }

    public enum Type { TIMED_ENTRY, CLASS, SEATED_EVENT }
    public enum Status { DRAFT, PUBLISHED, ARCHIVED }
    public record Seat(String id, String section, String row, int number, String zone, boolean accessible) {}
    public record PriceTier(String name, Money price) {}
    public record Offering(UUID id, UUID venueId, Type type, String name, String description,
                           int durationMinutes, int capacity, int maxPerOrder, Status status,
                           List<PriceTier> priceTiers, String cancellationPolicy, OffsetDateTime bookingOpensAt,
                           OffsetDateTime bookingClosesAt, boolean waitlistEnabled, List<Seat> seatMap) {}
}
