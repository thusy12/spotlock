package dev.spotlock.booking.adapter.in.web;

import java.util.List;
import java.util.UUID;

import dev.spotlock.booking.adapter.out.persistence.WebhookStore;
import dev.spotlock.booking.config.TenantContext;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
class WebhookController {
    private final WebhookStore hooks;

    WebhookController(WebhookStore hooks) {
        this.hooks = hooks;
    }

    record Target(String endpoint) {}

    @PostMapping("/webhook-subscriptions")
    ResponseEntity<WebhookStore.Created> subscribe(@AuthenticationPrincipal Jwt jwt, @RequestBody Target target,
            @RequestHeader("Idempotency-Key") UUID request) {
        var created = hooks.create(tenant(jwt), request, target.endpoint());
        return ResponseEntity.status(created.signingKey() == null ? HttpStatus.OK : HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore()).body(created);
    }

    @GetMapping("/webhook-subscriptions")
    List<WebhookStore.Subscription> subscriptions(@AuthenticationPrincipal Jwt jwt) {
        return hooks.list(tenant(jwt));
    }

    @DeleteMapping("/webhook-subscriptions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        hooks.remove(tenant(jwt), id);
    }

    @GetMapping("/webhook-deliveries")
    List<WebhookStore.Delivery> history(@AuthenticationPrincipal Jwt jwt) {
        return hooks.history(tenant(jwt));
    }

    @PostMapping("/webhook-deliveries/{id}/replay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void replay(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID request) {
        hooks.replay(tenant(jwt), id, request);
    }

    private UUID tenant(Jwt jwt) {
        return TenantContext.from(jwt).orElseThrow().tenantId();
    }
}
