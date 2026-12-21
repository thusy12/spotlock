package dev.spotlock.booking.adapter.out.persistence;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import dev.spotlock.booking.domain.ScheduleDefinition;

@Repository
@Transactional
public class ScheduleStore {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public ScheduleStore(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public boolean replace(UUID tenantId, UUID offeringId, ScheduleDefinition definition, Instant now) {
        var key = new ScheduleKey(tenantId, offeringId);
        scope(key);
        var details = lockOffering(key, false);
        if (details.isEmpty()) {
            return false;
        }

        jdbc.update("""
                INSERT INTO offering_schedule (tenant_id, offering_id, definition, refresh_after)
                VALUES (?, ?, CAST(? AS jsonb), ?)
                ON CONFLICT (tenant_id, offering_id) DO UPDATE SET
                    definition = EXCLUDED.definition, refresh_after = EXCLUDED.refresh_after
                """, tenantId, offeringId, json.writeValueAsString(definition), nextRefresh(details.get().zone(), now));
        regenerate(key, details.get(), definition, now);
        return true;
    }

    // The manager action already holds the offering lock. Keep one-off additions
    // in its schedule so the next rolling refresh retains them.
    boolean canAdd(UUID tenant, UUID offering, java.time.LocalDateTime start) {
        return definition(tenant, offering).map(schedule ->
                !schedule.blackoutDates().contains(start.toLocalDate())
                        && !schedule.slotExceptions().containsKey(start)).orElse(true);
    }

    void rememberAddition(UUID tenant, UUID offering, java.time.LocalDateTime start, int capacity) {
        definition(tenant, offering).ifPresent(schedule -> {
            var changes = new java.util.HashMap<>(schedule.slotExceptions());
            changes.put(start, new ScheduleDefinition.SlotException(ScheduleDefinition.Action.ADD, capacity));
            var updated = new ScheduleDefinition(schedule.recurrence(), schedule.blackoutDates(), changes);
            jdbc.update("""
                    UPDATE offering_schedule SET definition = CAST(? AS jsonb)
                    WHERE tenant_id = ? AND offering_id = ?
                    """, json.writeValueAsString(updated), tenant, offering);
        });
    }

    private Optional<ScheduleDefinition> definition(UUID tenant, UUID offering) {
        return jdbc.query("SELECT definition FROM offering_schedule WHERE tenant_id = ? AND offering_id = ?",
                (rs, i) -> json.readValue(rs.getString(1), ScheduleDefinition.class), tenant, offering)
                .stream().findFirst();
    }

    public List<ScheduleKey> due(Instant now) {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_scheduler");
        return jdbc.query("""
                SELECT tenant_id, offering_id FROM offering_schedule WHERE refresh_after <= ?
                ORDER BY refresh_after, tenant_id, offering_id LIMIT 100
                """, (row, index) -> new ScheduleKey(row.getObject("tenant_id", UUID.class),
                row.getObject("offering_id", UUID.class)), utc(now));
    }

    public void refresh(ScheduleKey key, Instant now) {
        scope(key);
        var details = lockOffering(key, true);
        if (details.isEmpty()) {
            return;
        }
        var definitions = jdbc.query("""
                SELECT definition FROM offering_schedule
                WHERE tenant_id = ? AND offering_id = ? AND refresh_after <= ?
                """, (row, index) -> json.readValue(row.getString("definition"), ScheduleDefinition.class),
                key.tenantId(), key.offeringId(), utc(now));
        if (!definitions.isEmpty()) {
            regenerate(key, details.get(), definitions.getFirst(), now);
            jdbc.update("""
                    UPDATE offering_schedule SET refresh_after = ? WHERE tenant_id = ? AND offering_id = ?
                    """, nextRefresh(details.get().zone(), now), key.tenantId(), key.offeringId());
        }
    }

    private Optional<OfferingDetails> lockOffering(ScheduleKey key, boolean skipLocked) {
        String sql = """
                SELECT o.duration_minutes, o.capacity, v.time_zone
                FROM offering o JOIN venue v ON v.tenant_id = o.tenant_id AND v.id = o.venue_id
                WHERE o.tenant_id = ? AND o.id = ? FOR UPDATE OF o
                """;
        return jdbc.query(skipLocked ? sql + " SKIP LOCKED" : sql,
                (row, index) -> new OfferingDetails(ZoneId.of(row.getString("time_zone")),
                        Duration.ofMinutes(row.getInt("duration_minutes")), row.getInt("capacity")),
                key.tenantId(), key.offeringId()).stream().findFirst();
    }

    private void regenerate(ScheduleKey key, OfferingDetails details, ScheduleDefinition definition, Instant now) {
        var planned = definition.plan(details.zone(), details.duration(), details.capacity(), now);
        var existing = jdbc.query("""
                SELECT starts_at FROM slot WHERE tenant_id = ? AND offering_id = ? AND starts_at > ?
                """, (row, index) -> row.getObject("starts_at", OffsetDateTime.class).toInstant(),
                key.tenantId(), key.offeringId(), utc(now));
        Set<Instant> retained = planned.stream().map(ScheduleDefinition.PlannedSlot::startsAt)
                .collect(Collectors.toSet());
        List<Object[]> removed = existing.stream().filter(start -> !retained.contains(start))
                .map(start -> new Object[] {key.tenantId(), key.offeringId(), utc(start)}).toList();
        if (!removed.isEmpty()) {
            // A hold remains part of the booking history even after it releases capacity.
            jdbc.batchUpdate("""
                    UPDATE slot s SET status = 'CANCELLED', version = version + 1
                    WHERE tenant_id = ? AND offering_id = ? AND starts_at = ?
                      AND held = 0 AND sold = 0 AND status <> 'CANCELLED'
                      AND EXISTS (SELECT 1 FROM booking_hold h WHERE h.tenant_id = s.tenant_id AND h.slot_id = s.id)
                    """, removed);
            jdbc.batchUpdate("""
                    DELETE FROM slot s WHERE tenant_id = ? AND offering_id = ? AND starts_at = ?
                      AND held = 0 AND sold = 0
                      AND NOT EXISTS (SELECT 1 FROM booking_hold h WHERE h.tenant_id = s.tenant_id AND h.slot_id = s.id)
                    """, removed);
        }

        List<Object[]> entries = planned.stream().map(slot -> new Object[] {
                key.tenantId(), UUID.randomUUID(), key.offeringId(), utc(slot.startsAt()), utc(slot.endsAt()),
                slot.capacity(), slot.cancelled() ? "CANCELLED" : "OPEN"
        }).toList();
        if (!entries.isEmpty()) {
            jdbc.batchUpdate("""
                    INSERT INTO slot (tenant_id, id, offering_id, starts_at, ends_at, capacity, status)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (tenant_id, offering_id, starts_at) DO UPDATE SET
                        ends_at = EXCLUDED.ends_at, capacity = EXCLUDED.capacity, status = EXCLUDED.status,
                        version = slot.version + 1
                    WHERE slot.held = 0 AND slot.sold = 0
                        AND (slot.ends_at, slot.capacity, slot.status)
                            IS DISTINCT FROM (EXCLUDED.ends_at, EXCLUDED.capacity, EXCLUDED.status)
                    """, entries);
        }
    }

    private void scope(ScheduleKey key) {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, key.tenantId().toString());
    }

    private static OffsetDateTime nextRefresh(ZoneId zone, Instant now) {
        return now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toOffsetDateTime();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    public record ScheduleKey(UUID tenantId, UUID offeringId) {}

    private record OfferingDetails(ZoneId zone, Duration duration, int capacity) {}
}
