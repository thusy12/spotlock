package dev.spotlock.booking.adapter.out.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class CheckoutHoldStore {
    private static final TypeReference<List<OfferingStore.PriceTier>> PRICE_TIERS = new TypeReference<>() {};
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public CheckoutHoldStore(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public Optional<CheckoutHold> findActive(UUID holdId) {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_checkout_lookup");
        jdbc.queryForObject("SELECT set_config('spotlock.checkout_hold_id', ?, true)", String.class, holdId.toString());
        var tenant = jdbc.query("SELECT tenant_id FROM booking_hold WHERE id = ?",
                (row, index) -> row.getObject("tenant_id", UUID.class), holdId).stream().findFirst();
        return tenant.flatMap(tenantId -> findWithinTenant(tenantId, holdId));
    }

    private Optional<CheckoutHold> findWithinTenant(UUID tenantId, UUID holdId) {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenantId.toString());
        return jdbc.query("""
                SELECT h.slot_id, h.quantity, o.max_per_order, h.expires_at, h.seat_zone, o.price_tiers, s.starts_at, s.ends_at, o.cancellation_policy
                FROM booking_hold h
                JOIN slot s ON s.tenant_id = h.tenant_id AND s.id = h.slot_id
                JOIN offering o ON o.tenant_id = s.tenant_id AND o.id = s.offering_id
                WHERE h.tenant_id = ? AND h.id = ? AND h.status = 'ACTIVE' AND h.expires_at > clock_timestamp()
                """, (row, index) -> new CheckoutHold(tenantId, row.getObject("slot_id", UUID.class),
                        row.getInt("quantity"), row.getInt("max_per_order"), row.getObject("expires_at", OffsetDateTime.class).toInstant(),
                        tiers(row.getString("price_tiers"), row.getString("seat_zone")),
                        row.getObject("starts_at", OffsetDateTime.class).toInstant(),
                        row.getObject("ends_at", OffsetDateTime.class).toInstant(), row.getString("cancellation_policy")), tenantId, holdId)
                .stream().findFirst();
    }

    private List<OfferingStore.PriceTier> tiers(String prices, String zone) {
        var tiers = json.readValue(prices, PRICE_TIERS);
        return zone == null ? tiers : tiers.stream().filter(tier -> tier.name().equals(zone)).toList();
    }

    public record CheckoutHold(UUID tenantId, UUID slotId, int quantity, int maxPerOrder, Instant expiresAt,
                               List<OfferingStore.PriceTier> priceTiers, Instant startsAt, Instant endsAt, String cancellationPolicy) {}
}
