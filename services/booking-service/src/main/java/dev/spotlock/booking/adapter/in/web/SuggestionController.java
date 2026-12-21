package dev.spotlock.booking.adapter.in.web;

import java.util.UUID;

import dev.spotlock.booking.adapter.out.persistence.AttendanceClient;
import dev.spotlock.booking.adapter.out.persistence.SuggestionStore;
import dev.spotlock.booking.config.TenantContext;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/suggestions")
class SuggestionController {
    private final SuggestionStore suggestions;
    private final AttendanceClient attendance;

    SuggestionController(SuggestionStore suggestions, AttendanceClient attendance) {
        this.suggestions = suggestions;
        this.attendance = attendance;
    }

    @GetMapping
    ResponseEntity<SuggestionStore.Preview> preview(@AuthenticationPrincipal Jwt jwt, @RequestParam UUID slotId) {
        var tenant = tenant(jwt);
        var estimates = attendance.estimates(slotId, jwt.getTokenValue());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(suggestions.preview(tenant, jwt.getSubject(), slotId, estimates));
    }

    @PostMapping("/{id}/apply")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void apply(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key) {
        suggestions.apply(tenant(jwt), jwt.getSubject(), id, key);
    }

    private static UUID tenant(Jwt jwt) {
        if (jwt.getSubject() == null || jwt.getSubject().isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return TenantContext.from(jwt).orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN)).tenantId();
    }
}
