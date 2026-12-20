package dev.spotlock.order.checkout;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import dev.spotlock.order.messaging.OrderEvents;
import dev.spotlock.order.ticket.TicketSigner;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
class CheckInStore {
    private final JdbcTemplate jdbc;
    private final TicketSigner signer;
    private final OrderEvents events;

    CheckInStore(JdbcTemplate jdbc, TicketSigner signer, OrderEvents events) {
        this.jdbc = jdbc;
        this.signer = signer;
        this.events = events;
    }

    @Transactional(readOnly = true)
    public List<Ticket> manifest(UUID tenant, UUID slot) {
        scope(tenant);
        return jdbc.query("""
                SELECT t.id, t.order_id, t.position, o.customer_name,
                       encode(sha256(convert_to(t.qr_payload, 'UTF8')), 'hex'), t.used_at, t.door
                FROM ticket t JOIN checkout_order o ON o.tenant_id = t.tenant_id AND o.id = t.order_id
                WHERE t.tenant_id = ? AND t.slot_id = ? AND t.status IN ('VALID', 'USED') AND o.status = 'CONFIRMED'
                ORDER BY o.customer_name, t.order_id, t.position
                """, (rs, i) -> new Ticket(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                rs.getString(4), rs.getString(5), rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant(),
                rs.getString(7)), tenant, slot);
    }

    @Transactional
    public Result scan(UUID tenant, String actor, UUID key, CheckInController.Scan scan) {
        scope(tenant);
        UUID id = scan.ticketId() == null ? ticketId(scan.payload()) : scan.ticketId();
        if (id == null) {
            return Result.invalid();
        }
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", tenant + ":scan:" + key);
        var previous = jdbc.queryForList("""
                SELECT id FROM ticket WHERE tenant_id = ? AND scan_id = ?
                """, UUID.class, tenant, key);
        if (!previous.isEmpty() && !id.equals(previous.getFirst())) {
            throw reused();
        }
        var ticket = jdbc.query("""
                SELECT t.order_id, t.slot_id, t.position, o.customer_name, t.status, t.used_at, t.door,
                       t.scan_id, t.device_id, t.checked_in_by
                FROM ticket t JOIN checkout_order o ON o.tenant_id = t.tenant_id AND o.id = t.order_id
                WHERE t.tenant_id = ? AND t.id = ? AND o.status = 'CONFIRMED' AND t.status IN ('VALID', 'USED')
                FOR UPDATE OF t
                """, (rs, i) -> new Locked(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                rs.getString(4), rs.getString(5), rs.getObject(6, OffsetDateTime.class), rs.getString(7),
                rs.getObject(8, UUID.class), rs.getObject(9, UUID.class), rs.getString(10)), tenant, id)
                .stream().findFirst().orElse(null);
        if (ticket == null || (scan.payload() != null
                && !signer.verify(scan.payload(), tenant, ticket.order(), ticket.slot(), id))) {
            return Result.invalid();
        }
        if (!ticket.slot().equals(scan.slotId())) {
            return new Result("WRONG_EVENT", null, null, null, 0, null, null);
        }
        String door = scan.door().strip();
        if ("USED".equals(ticket.status())) {
            boolean replay = key.equals(ticket.key());
            if (replay && (!scan.deviceId().equals(ticket.device()) || !door.equals(ticket.door())
                    || !actor.equals(ticket.actor()))) {
                throw reused();
            }
            return ticket.result(replay ? "VALID" : "ALREADY_USED", id, ticket.used().toInstant(), ticket.door());
        }
        // Server lock order decides conflicts. A client clock must never replace an earlier admission.
        var used = jdbc.queryForObject("""
                UPDATE ticket SET status = 'USED', checked_in_at = clock_timestamp(),
                    used_at = LEAST(?, clock_timestamp()), door = ?, device_id = ?, checked_in_by = ?, scan_id = ?
                WHERE tenant_id = ? AND id = ? AND status = 'VALID' RETURNING used_at
                """, OffsetDateTime.class, scan.scannedAt() == null ? null : scan.scannedAt().atOffset(ZoneOffset.UTC),
                door, scan.deviceId(), actor, key, tenant, id);
        events.checkedIn(tenant, ticket.order(), id, ticket.slot(), used.toInstant(), door);
        return ticket.result("VALID", id, used.toInstant(), door);
    }

    private static UUID ticketId(String payload) {
        String[] fields = payload.split("\\.", -1);
        if (fields.length != 6) {
            return null;
        }
        try {
            return UUID.fromString(fields[4]);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static ResponseStatusException reused() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "This scan key has already been used.");
    }

    private void scope(UUID tenant) {
        jdbc.execute("SET LOCAL ROLE spotlock_order_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenant.toString());
    }

    record Ticket(UUID ticketId, UUID orderId, int position, String name, String digest, Instant usedAt, String door) {}

    record Result(String result, UUID ticketId, UUID orderId, String name, int position, Instant usedAt, String door) {
        static Result invalid() {
            return new Result("INVALID", null, null, null, 0, null, null);
        }
    }

    private record Locked(UUID order, UUID slot, int position, String name, String status, OffsetDateTime used,
                          String door, UUID key, UUID device, String actor) {
        Result result(String result, UUID id, Instant at, String entrance) {
            return new Result(result, id, order, name, position, at, entrance);
        }
    }
}
