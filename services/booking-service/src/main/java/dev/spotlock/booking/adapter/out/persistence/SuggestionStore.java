package dev.spotlock.booking.adapter.out.persistence;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import dev.spotlock.events.EventEnvelope;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class SuggestionStore {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final ScheduleStore schedules;
    private final OutboxWriter outbox;

    public SuggestionStore(JdbcTemplate jdbc, JsonMapper json, ScheduleStore schedules, OutboxWriter outbox) {
        this.jdbc = jdbc;
        this.json = json;
        this.schedules = schedules;
        this.outbox = outbox;
    }

    public record Group(UUID id, int quantity, int position, Double attendance) {}
    public record Proposal(UUID id, String version, List<Group> groups, Instant start, Instant end, int capacity) {}
    public record Preview(int waiting, Proposal session, Proposal ranking) {}
    private record Slot(UUID offering, UUID venue, Instant start, Instant end, int duration, int capacity,
                        int sold, int limit, long version, String zone, boolean early) {}
    private record Saved(UUID slot, String hash, Proposal proposal, UUID key, boolean expired) {}

    @Transactional
    public Preview preview(UUID tenant, String actor, UUID slot, List<AttendanceClient.Estimate> estimates) {
        scope(tenant);
        var info = details(tenant, slot, false);
        var queue = waiting(tenant, slot);
        int demand = queue.stream().mapToInt(Group::quantity).sum();
        String hash = fingerprint(info, queue);
        var session = extra(tenant, info, demand);
        var ranking = rank(queue, estimates);
        if (session != null) {
            save(tenant, actor, slot, hash, session);
        }
        if (ranking != null) {
            save(tenant, actor, slot, hash, ranking);
        }
        return new Preview(demand, session, ranking);
    }

    private Proposal extra(UUID tenant, Slot info, int demand) {
        if (!info.early() || info.sold() != info.capacity() || demand < Math.max(2, (info.capacity() + 1) / 2)) {
            return null;
        }
        var start = info.end();
        var end = start.plusSeconds(info.duration() * 60L);
        var zone = ZoneId.of(info.zone());
        if (!start.atZone(zone).toLocalDate().equals(info.start().atZone(zone).toLocalDate())
                || !end.atZone(zone).toLocalDate().equals(start.atZone(zone).toLocalDate())
                || zone.getRules().getValidOffsets(start.atZone(zone).toLocalDateTime()).size() != 1) {
            return null;
        }
        boolean overlap = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM slot s JOIN offering o
                    ON o.tenant_id = s.tenant_id AND o.id = s.offering_id
                    WHERE s.tenant_id = ? AND o.venue_id = ? AND s.starts_at < ? AND s.ends_at > ?)
                """, Boolean.class, tenant, info.venue(), java.sql.Timestamp.from(end), java.sql.Timestamp.from(start)));
        if (overlap || !schedules.canAdd(tenant, info.offering(), start.atZone(zone).toLocalDateTime())) {
            return null;
        }
        return new Proposal(UUID.randomUUID(), "early-sellout-v1", List.of(), start, end, info.capacity());
    }

    private static Proposal rank(List<Group> queue, List<AttendanceClient.Estimate> estimates) {
        if (queue.size() < 2) {
            return null;
        }
        var scores = estimates.stream()
                .filter(score -> score.attendance() >= 0 && score.attendance() <= 1 && score.version() != null)
                .collect(Collectors.toMap(AttendanceClient.Estimate::entryId, Function.identity(), (first, next) -> first));
        boolean complete = queue.stream().allMatch(group -> scores.containsKey(group.id()));
        // Never compare a model estimate with a missing value. Stable ties keep the current order.
        var ranked = queue.stream().map(group -> new Group(group.id(), group.quantity(), group.position(),
                        complete ? scores.get(group.id()).attendance() : null))
                .sorted(Comparator.comparing(Group::attendance, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparingInt(Group::quantity)).toList();
        String version = complete ? scores.get(queue.getFirst().id()).version() + "-waitlist-v1" : "group-fit-v1";
        return new Proposal(UUID.randomUUID(), version, ranked, null, null, 0);
    }

    @Transactional
    public void apply(UUID tenant, String actor, UUID id, UUID key) {
        scope(tenant);
        var saved = jdbc.query("""
                SELECT slot_id, input_hash, proposal, request_key, created_at < clock_timestamp() - interval '10 minutes'
                FROM suggestion_audit WHERE tenant_id = ? AND id = ? AND actor = ? FOR UPDATE
                """, (rs, i) -> new Saved(rs.getObject(1, UUID.class), rs.getString(2),
                json.readValue(rs.getString(3), Proposal.class), rs.getObject(4, UUID.class), rs.getBoolean(5)),
                tenant, id, actor).stream().findFirst().orElseThrow(SuggestionStore::missing);
        if (key.equals(saved.key())) {
            return;
        }
        if (saved.key() != null || saved.expired()) {
            throw stale();
        }
        var info = details(tenant, saved.slot(), true);
        var queue = waiting(tenant, saved.slot());
        if (!saved.hash().equals(fingerprint(info, queue))) {
            throw stale();
        }
        try {
            if (saved.proposal().start() == null) {
                prioritize(tenant, saved);
            } else {
                addSession(tenant, info, saved.proposal(), queue);
            }
            jdbc.update("""
                    UPDATE suggestion_audit SET request_key = ?, applied_at = clock_timestamp()
                    WHERE tenant_id = ? AND id = ?
                    """, key, tenant, id);
        } catch (DuplicateKeyException duplicate) {
            throw stale();
        }
    }

    private void prioritize(UUID tenant, Saved saved) {
        var order = saved.proposal().groups().stream().map(Group::id).toList();
        int applied = jdbc.update("""
                UPDATE waitlist_entry w SET approved_rank = ranked.position_id::integer
                FROM jsonb_array_elements_text(CAST(? AS jsonb)) WITH ORDINALITY AS ranked(id, position_id)
                WHERE w.tenant_id = ? AND w.slot_id = ? AND w.status = 'WAITING' AND w.id = ranked.id::uuid
                """, json.writeValueAsString(order), tenant, saved.slot());
        if (applied != order.size()) {
            throw stale();
        }
    }

    private void addSession(UUID tenant, Slot info, Proposal plan, List<Group> queue) {
        if (extra(tenant, info, queue.stream().mapToInt(Group::quantity).sum()) == null) {
            throw stale();
        }
        schedules.rememberAddition(tenant, info.offering(), plan.start().atZone(ZoneId.of(info.zone())).toLocalDateTime(),
                plan.capacity());
        UUID added = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO slot (tenant_id, id, offering_id, starts_at, ends_at, capacity, status)
                VALUES (?, ?, ?, ?, ?, ?, 'OPEN')
                """, tenant, added, info.offering(), java.sql.Timestamp.from(plan.start()),
                java.sql.Timestamp.from(plan.end()), plan.capacity());
        outbox.append("booking.slots", added.toString(), new EventEnvelope<>(UUID.randomUUID(), "slot.created",
                1, Instant.now(), tenant, plan.id().toString(), Map.of("slotId", added, "offeringId", info.offering(),
                "startsAt", plan.start(), "endsAt", plan.end(), "capacity", plan.capacity())));
    }

    private Slot details(UUID tenant, UUID slot, boolean lock) {
        String sql = """
                SELECT o.id, v.id, s.starts_at, s.ends_at, o.duration_minutes, s.capacity, s.sold,
                       o.max_per_order, s.version, v.time_zone, s.starts_at >= statement_timestamp() + interval '24 hours'
                FROM slot s JOIN offering o ON o.tenant_id = s.tenant_id AND o.id = s.offering_id
                JOIN venue v ON v.tenant_id = o.tenant_id AND v.id = o.venue_id
                WHERE s.tenant_id = ? AND s.id = ? AND s.status = 'OPEN' AND o.status = 'PUBLISHED'
                  AND s.starts_at > clock_timestamp()
                  AND (o.booking_opens_at IS NULL OR o.booking_opens_at <= clock_timestamp())
                  AND (o.booking_closes_at IS NULL OR o.booking_closes_at > clock_timestamp())
                """;
        return jdbc.query(lock ? sql + " FOR UPDATE OF v, o, s" : sql, (rs, i) -> new Slot(
                rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getTimestamp(3).toInstant(),
                rs.getTimestamp(4).toInstant(), rs.getInt(5), rs.getInt(6), rs.getInt(7),
                rs.getInt(8), rs.getLong(9), rs.getString(10), rs.getBoolean(11)), tenant, slot)
                .stream().findFirst().orElseThrow(SuggestionStore::missing);
    }

    private List<Group> waiting(UUID tenant, UUID slot) {
        return jdbc.query("""
                SELECT id, quantity FROM waitlist_entry WHERE tenant_id = ? AND slot_id = ? AND status = 'WAITING'
                ORDER BY approved_rank NULLS LAST, position_id
                """, (rs, i) -> new Group(rs.getObject(1, UUID.class), rs.getInt(2), i + 1, null), tenant, slot);
    }

    private void save(UUID tenant, String actor, UUID slot, String hash, Proposal plan) {
        jdbc.update("""
                INSERT INTO suggestion_audit (tenant_id, id, slot_id, actor, model_version, input_hash, proposal)
                VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                """, tenant, plan.id(), slot, actor, plan.version(), hash, json.writeValueAsString(plan));
    }

    private String fingerprint(Slot info, List<Group> queue) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsBytes(List.of(info, queue))));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private void scope(UUID tenant) {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenant.toString());
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    private static ResponseStatusException stale() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Refresh suggestions before applying.");
    }
}
