package dev.spotlock.ai;

import java.util.List;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PredictionController {
    private final PredictionService service;

    PredictionController(PredictionService service) {
        this.service = service;
    }

    @GetMapping("/usage/ai")
    List<PredictionService.Usage> usage(@AuthenticationPrincipal Jwt jwt) {
        return service.usage(PredictionSecurity.tenant(jwt));
    }

    @GetMapping("/internal/waitlist-estimates")
    ResponseEntity<List<PredictionService.Estimate>> estimates(@AuthenticationPrincipal Jwt jwt,
            @RequestParam UUID slotId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.estimates(PredictionSecurity.tenant(jwt), slotId));
    }

    @GetMapping("/predictions/no-show")
    ResponseEntity<List<PredictionService.Risk>> predict(@AuthenticationPrincipal Jwt jwt,
            @RequestParam UUID slotId, @RequestParam(required = false) UUID orderId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.predict(PredictionSecurity.tenant(jwt), jwt.getSubject(), slotId, orderId));
    }

    @PostMapping("/predictions/{id}/decision")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void decide(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key,
                @RequestParam PredictionService.Decision decision) {
        service.decide(PredictionSecurity.tenant(jwt), jwt.getSubject(), id, key, decision);
    }
}
