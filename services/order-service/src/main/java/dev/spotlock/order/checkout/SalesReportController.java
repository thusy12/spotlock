package dev.spotlock.order.checkout;

import java.sql.Timestamp;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Transactional(readOnly = true)
public class SalesReportController {
    private final JdbcTemplate jdbc;

    SalesReportController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public static boolean permitted(Jwt jwt) {
        try {
            BookingManagementController.managerTenant(jwt);
            return true;
        } catch (ResponseStatusException denied) {
            return false;
        }
    }

    private UUID scope(Jwt jwt) {
        var tenant = BookingManagementController.managerTenant(jwt);
        jdbc.execute("SET LOCAL ROLE spotlock_order_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenant.toString());
        return tenant;
    }

    record Sales(UUID slotId, String currency, String net, long eligible, long missed) {}
    record Usage(String month, long bookings, long tickets) {}

    @GetMapping("/usage/orders")
    public List<Usage> usage(@AuthenticationPrincipal Jwt jwt) {
        return jdbc.query("""
                SELECT to_char(occurred_at AT TIME ZONE 'UTC', 'YYYY-MM'),
                       count(*) FILTER (WHERE kind='booking'), count(*) FILTER (WHERE kind='ticket')
                FROM order_usage_event WHERE tenant_id=? GROUP BY 1 ORDER BY 1 DESC
                """, (rs, i) -> new Usage(rs.getString(1), rs.getLong(2), rs.getLong(3)), scope(jwt));
    }

    @GetMapping("/reports/sales")
    public List<Sales> sales(@AuthenticationPrincipal Jwt jwt, @RequestParam LocalDate from,
                             @RequestParam LocalDate to, @RequestParam String zone) {
        var tenant = scope(jwt);
        if (!to.isAfter(from) || to.isAfter(from.plusDays(31))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        try {
            var tz = ZoneId.of(zone);
            return jdbc.query("""
                    SELECT o.slot_id, o.currency, sum(o.total - coalesce(o.cancellation_refund, 0)),
                           sum(t.eligible), sum(t.missed)
                    FROM checkout_order o
                    JOIN LATERAL (
                        SELECT count(*) FILTER (WHERE status IN ('VALID','USED') AND o.ends_at <= now()) AS eligible,
                               count(*) FILTER (WHERE status='VALID' AND o.ends_at <= now()) AS missed
                        FROM ticket WHERE tenant_id=o.tenant_id AND order_id=o.id HAVING count(*) > 0
                    ) t ON true
                    WHERE o.tenant_id=? AND o.starts_at>=? AND o.starts_at<?
                      AND o.status IN ('CONFIRMED','CANCELLED','REFUNDED')
                    GROUP BY o.slot_id, o.currency ORDER BY o.slot_id, o.currency
                    """, (rs, i) -> new Sales(rs.getObject(1, UUID.class), rs.getString(2),
                    rs.getBigDecimal(3).toPlainString(), rs.getLong(4), rs.getLong(5)), tenant,
                    Timestamp.from(from.atStartOfDay(tz).toInstant()), Timestamp.from(to.atStartOfDay(tz).toInstant()));
        } catch (DateTimeException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
    }
}
