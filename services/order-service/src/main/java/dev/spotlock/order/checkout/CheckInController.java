package dev.spotlock.order.checkout;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class CheckInController {
    private final CheckInStore store;

    CheckInController(CheckInStore store) {
        this.store = store;
    }

    @GetMapping("/check-ins/manifest")
    ResponseEntity<List<CheckInStore.Ticket>> manifest(@AuthenticationPrincipal Jwt jwt, @RequestParam UUID slotId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(store.manifest(staff(jwt), slotId));
    }

    @PostMapping("/check-ins")
    ResponseEntity<CheckInStore.Result> scan(@AuthenticationPrincipal Jwt jwt,
            @RequestHeader("Idempotency-Key") UUID key, @RequestBody Scan scan) {
        UUID tenant = staff(jwt);
        if (scan.slotId() == null || scan.deviceId() == null || scan.door() == null || scan.door().isBlank()
                || scan.door().length() > 80 || (scan.payload() == null) == (scan.ticketId() == null)
                || (scan.payload() != null && scan.payload().length() > 512)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply a session, device, door and one ticket.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(store.scan(tenant, jwt.getSubject(), key, scan));
    }

    private static UUID staff(Jwt jwt) {
        if (jwt.getSubject() == null || jwt.getSubject().isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return BookingManagementController.tenant(jwt);
    }

    record Scan(UUID slotId, String door, UUID deviceId, String payload, UUID ticketId, Instant scannedAt) {}
}
