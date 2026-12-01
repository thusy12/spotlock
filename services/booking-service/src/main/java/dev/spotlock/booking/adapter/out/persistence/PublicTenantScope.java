package dev.spotlock.booking.adapter.out.persistence;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class PublicTenantScope {
    private final JdbcTemplate jdbc;

    PublicTenantScope(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<UUID> resolveWithinTransaction(String slug) {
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
}
