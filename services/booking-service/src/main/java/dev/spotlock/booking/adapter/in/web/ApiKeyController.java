package dev.spotlock.booking.adapter.in.web;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import dev.spotlock.booking.adapter.out.persistence.ApiKeyStore;
import dev.spotlock.booking.config.TenantContext;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@SecurityRequirement(name = "bearer")
@RestController
class ApiKeyController {
    private final ApiKeyStore keys;

    ApiKeyController(ApiKeyStore keys) {
        this.keys = keys;
    }

    record Request(Set<String> scopes) {}

    @GetMapping("/tenant/plan")
    ApiKeyStore.Plan plan(@AuthenticationPrincipal Jwt jwt) {
        return keys.plan(tenant(jwt));
    }

    @PostMapping("/api-keys")
    ResponseEntity<ApiKeyStore.Issued> issue(@AuthenticationPrincipal Jwt jwt,
            @RequestHeader("Idempotency-Key") UUID request, @RequestBody Request body) {
        var issued = keys.issue(tenant(jwt), request, body.scopes());
        return ResponseEntity.status(issued.token() == null ? HttpStatus.OK : HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore()).body(issued);
    }

    @GetMapping("/api-keys")
    List<ApiKeyStore.Summary> list(@AuthenticationPrincipal Jwt jwt) {
        return keys.list(tenant(jwt));
    }

    @DeleteMapping("/api-keys/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        keys.revoke(tenant(jwt), id);
    }

    private static UUID tenant(Jwt jwt) {
        return TenantContext.from(jwt).orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN)).tenantId();
    }
}
