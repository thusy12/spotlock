package dev.spotlock.booking;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

final class SlotFixture {
    static UUID createSlot(JdbcTemplate jdbc, UUID tenant, String slug) {
        UUID venue = UUID.randomUUID();
        UUID offering = UUID.randomUUID();
        UUID slot = UUID.randomUUID();
        OffsetDateTime start = OffsetDateTime.now().plusDays(1);
        jdbc.update("""
                INSERT INTO tenant (id, slug, name, country, currency, time_zone)
                VALUES (?, ?, 'Demo', 'LK', 'LKR', 'Asia/Colombo')
                """, tenant, slug);
        jdbc.update("""
                INSERT INTO venue (tenant_id, id, name, address, time_zone)
                VALUES (?, ?, 'Studio', '1 Main Street', 'Asia/Colombo')
                """, tenant, venue);
        jdbc.update("""
                INSERT INTO offering (tenant_id, id, venue_id, type, name, duration_minutes,
                    capacity, max_per_order, status, price_tiers)
                VALUES (?, ?, ?, 'CLASS', 'Pottery', 60, 4, 4, 'PUBLISHED', '[]'::jsonb)
                """, tenant, offering, venue);
        jdbc.update("""
                INSERT INTO slot (tenant_id, id, offering_id, starts_at, ends_at, capacity, status)
                VALUES (?, ?, ?, ?, ?, 4, 'OPEN')
                """, tenant, slot, offering, start, start.plusHours(1));
        return slot;
    }
}
