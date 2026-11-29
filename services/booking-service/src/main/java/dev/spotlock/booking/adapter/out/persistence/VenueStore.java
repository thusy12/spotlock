package dev.spotlock.booking.adapter.out.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
public class VenueStore {
    private static final RowMapper<Venue> VENUE = (row, index) -> new Venue(
            row.getObject("id", UUID.class), row.getString("name"),
            row.getString("address"), row.getString("time_zone"));

    private final JdbcTemplate jdbc;

    public VenueStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Venue> list(UUID tenantId) {
        scope(tenantId);
        return jdbc.query("""
                SELECT id, name, address, time_zone FROM venue WHERE tenant_id = ? ORDER BY name, id
                """, VENUE, tenantId);
    }

    public Optional<Venue> find(UUID tenantId, UUID id) {
        scope(tenantId);
        return jdbc.query("""
                SELECT id, name, address, time_zone FROM venue WHERE tenant_id = ? AND id = ?
                """, VENUE, tenantId, id).stream().findFirst();
    }

    public Optional<Venue> create(UUID tenantId, String name, String address, String timeZone) {
        scope(tenantId);
        UUID id = UUID.randomUUID();
        return jdbc.query("""
                INSERT INTO venue (tenant_id, id, name, address, time_zone)
                SELECT id, ?, ?, ?, ? FROM tenant WHERE id = ?
                RETURNING id, name, address, time_zone
                """, VENUE, id, name, address, timeZone, tenantId).stream().findFirst();
    }

    public Optional<Venue> update(UUID tenantId, UUID id, String name, String address, String timeZone) {
        scope(tenantId);
        return jdbc.query("""
                UPDATE venue SET name = ?, address = ?, time_zone = ? WHERE tenant_id = ? AND id = ?
                RETURNING id, name, address, time_zone
                """, VENUE, name, address, timeZone, tenantId, id).stream().findFirst();
    }

    public boolean delete(UUID tenantId, UUID id) {
        scope(tenantId);
        return jdbc.update("DELETE FROM venue WHERE tenant_id = ? AND id = ?", tenantId, id) != 0;
    }

    private void scope(UUID tenantId) {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenantId.toString());
    }

    public record Venue(UUID id, String name, String address, String timeZone) {}
}
