package dev.spotlock.order.checkout;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import dev.spotlock.order.domain.OrderStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/orders")
class BookingManagementController {
    private final OrderStore orders;

    BookingManagementController(OrderStore orders) {
        this.orders = orders;
    }

    @GetMapping
    ResponseEntity<List<OrderStore.BookingRow>> list(@AuthenticationPrincipal Jwt jwt,
            @RequestParam LocalDate from, @RequestParam String zone, @RequestParam(required = false) OrderStatus status) {
        var tenant = tenant(jwt);
        try {
            var timeZone = ZoneId.of(zone);
            var start = from.atStartOfDay(timeZone).toInstant();
            var end = from.plusWeeks(1).atStartOfDay(timeZone).toInstant();
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(orders.bookings(tenant, start, end, status == null ? "ALL" : status.name()));
        } catch (DateTimeException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
    }

    @PostMapping("/{id}/remind")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void remind(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key) {
        if (!orders.remind(tenant(jwt), id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
    }

    @PostMapping("/{id}/resend")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void resend(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        if (!orders.requestResend(tenant(jwt), id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    static UUID tenant(Jwt jwt) {
        return tenant(jwt, Set.of("OWNER", "MANAGER", "STAFF"));
    }

    static UUID managerTenant(Jwt jwt) {
        if (jwt.getSubject() == null || jwt.getSubject().isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return tenant(jwt, Set.of("OWNER", "MANAGER"));
    }

    private static UUID tenant(Jwt jwt, Set<String> allowed) {
        if ("spotlock-web".equals(jwt.getClaims().get("azp"))
                && jwt.getClaims().get("realm_access") instanceof Map<?, ?> access
                && access.get("roles") instanceof Collection<?> roles
                && roles.stream().anyMatch(allowed::contains)
                && jwt.getClaims().get("tenant_id") instanceof String value
                && value.matches("(?i)[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")) {
            return UUID.fromString(value);
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
}
