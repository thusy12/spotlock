package dev.spotlock.booking.adapter.in.web;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.UUID;

import dev.spotlock.booking.adapter.out.persistence.ApiKeyStore;
import dev.spotlock.booking.config.TenantContext;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import org.springframework.web.bind.annotation.PathVariable;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@SecurityScheme(name = "businessKey", type = SecuritySchemeType.APIKEY, in = SecuritySchemeIn.HEADER, paramName = "X-API-Key")
@RestController
public class SlotReportController {
    private final JdbcTemplate jdbc;

    public SlotReportController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @io.swagger.v3.oas.annotations.Hidden
    @GetMapping("/internal/api-key")
    public ApiKeyStore.Access identity(@AuthenticationPrincipal ApiKeyStore.Access access) {
        return access;
    }

    @SecurityRequirement(name = "businessKey")
    @GetMapping("/api/slots/{id}")
    @Transactional(readOnly = true)
    public ReportSlot details(@AuthenticationPrincipal ApiKeyStore.Access access, @PathVariable UUID id) {
        scope(access.tenantId());
        return jdbc.query("""
                SELECT s.id, s.offering_id, o.name, o.type, s.starts_at, s.ends_at,
                       s.capacity, s.sold, s.held, s.status
                FROM slot s JOIN offering o ON o.tenant_id = s.tenant_id AND o.id = s.offering_id
                WHERE s.tenant_id = ? AND s.id = ?
                """, SlotReportController::slotRow, access.tenantId(), id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @SecurityRequirement(name = "businessKey")
    @GetMapping("/api/slots/{id}/waitlist")
    @Transactional(readOnly = true)
    public WaitlistTotals totals(@AuthenticationPrincipal ApiKeyStore.Access access, @PathVariable UUID id) {
        var tenant = access.tenantId();
        scope(tenant);
        return jdbc.query("""
                SELECT count(w.quantity), COALESCE(sum(w.quantity), 0)
                FROM slot s LEFT JOIN waitlist_entry w
                  ON w.tenant_id = s.tenant_id AND w.slot_id = s.id AND w.status = 'WAITING'
                WHERE s.tenant_id = ? AND s.id = ? GROUP BY s.id
                """, (row, index) -> new WaitlistTotals(row.getLong(1), row.getLong(2)), tenant, id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public record Refill(UUID slotId, long offered, long filled) {}

    @GetMapping("/reports/refills")
    @SecurityRequirement(name = "bearer")
    @Transactional(readOnly = true)
    public List<Refill> refills(@AuthenticationPrincipal Jwt jwt, @RequestParam LocalDate from,
                                @RequestParam LocalDate to) {
        if (!to.isAfter(from) || to.isAfter(from.plusDays(31))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        var tenant = TenantContext.from(jwt).orElseThrow().tenantId();
        scope(tenant);
        return jdbc.query("""
                SELECT s.id, sum(w.quantity), coalesce(sum(w.quantity) FILTER (WHERE h.status='CONVERTED'),0)
                FROM slot s JOIN tenant t ON t.id=s.tenant_id
                JOIN waitlist_entry w ON w.tenant_id=s.tenant_id AND w.slot_id=s.id
                LEFT JOIN booking_hold h ON h.tenant_id=w.tenant_id AND h.id=w.hold_id
                WHERE s.tenant_id=? AND s.starts_at >= (?::date::timestamp AT TIME ZONE t.time_zone)
                  AND s.starts_at < (?::date::timestamp AT TIME ZONE t.time_zone) AND w.status != 'WAITING'
                GROUP BY s.id
                """, (rs, i) -> new Refill(rs.getObject(1, UUID.class), rs.getLong(2), rs.getLong(3)),
                tenant, from, to);
    }

    public record WaitlistTotals(long groups, long spots) {}

    @SecurityRequirement(name = "businessKey")
    @GetMapping("/api/slots")
    @Transactional(readOnly = true)
    public SlotReport sessions(@AuthenticationPrincipal ApiKeyStore.Access access,
            @RequestParam(required = false) UUID offeringId, @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) {
        return report(access.tenantId(), offeringId, from, to);
    }

    @SecurityRequirement(name = "bearer")
    @GetMapping("/slots")
    @Transactional(readOnly = true)
    public SlotReport report(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) UUID offeringId,
            @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        var tenant = TenantContext.from(jwt).orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN)).tenantId();
        return report(tenant, offeringId, from, to);
    }

    private void scope(UUID tenant) {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenant.toString());
    }

    private SlotReport report(UUID tenant, UUID offeringId, LocalDate from, LocalDate to) {
        scope(tenant);
        var business = jdbc.query("SELECT name, time_zone, slug FROM tenant WHERE id = ?",
                (row, index) -> new Business(row.getString(1), ZoneId.of(row.getString(2)), row.getString(3)), tenant)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var today = LocalDate.now(business.zone());
        var start = from == null ? today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) : from;
        var end = to == null ? start.plusWeeks(1) : to;
        if (!end.isAfter(start) || end.isAfter(start.plusDays(31))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a range of 1 to 31 days.");
        }
        var slots = jdbc.query("""
                SELECT s.id, s.offering_id, o.name, o.type, s.starts_at, s.ends_at,
                       s.capacity, s.sold, s.held, s.status
                FROM slot s JOIN offering o ON o.tenant_id = s.tenant_id AND o.id = s.offering_id
                WHERE s.tenant_id = ? AND s.starts_at >= ? AND s.starts_at < ?
                  AND (CAST(? AS uuid) IS NULL OR s.offering_id = ?)
                ORDER BY s.starts_at, o.name, s.id
                """, SlotReportController::slotRow,
                tenant, start.atStartOfDay(business.zone()).toOffsetDateTime(),
                end.atStartOfDay(business.zone()).toOffsetDateTime(), offeringId, offeringId);
        return new SlotReport(business.name(), business.slug(), business.zone().getId(), today, start, end, slots);
    }

    private static ReportSlot slotRow(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        return new ReportSlot(row.getObject("id", UUID.class),
                row.getObject("offering_id", UUID.class), row.getString("name"), row.getString("type"),
                row.getObject("starts_at", OffsetDateTime.class).toInstant(),
                row.getObject("ends_at", OffsetDateTime.class).toInstant(), row.getInt("capacity"),
                row.getInt("sold"), row.getInt("held"), row.getString("status"));
    }

    private record Business(String name, ZoneId zone, String slug) {}
    public record SlotReport(String business, String slug, String timeZone, LocalDate today, LocalDate from,
                             LocalDate to, List<ReportSlot> slots) {}
    public record ReportSlot(UUID id, UUID offeringId, String name, String type, Instant startsAt,
                             Instant endsAt, int capacity, int sold, int held, String status) {}
}
