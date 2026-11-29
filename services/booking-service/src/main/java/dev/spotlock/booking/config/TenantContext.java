package dev.spotlock.booking.config;

import java.util.Optional;
import java.util.UUID;

import org.springframework.security.oauth2.jwt.Jwt;

public record TenantContext(UUID tenantId) {
    public static Optional<TenantContext> from(Jwt jwt) {
        if (jwt == null || !(jwt.getClaims().get("tenant_id") instanceof String value)) {
            return Optional.empty();
        }

        try {
            UUID tenantId = UUID.fromString(value);
            return tenantId.toString().equalsIgnoreCase(value)
                    ? Optional.of(new TenantContext(tenantId))
                    : Optional.empty();
        } catch (IllegalArgumentException exception) {
            return Optional.empty();
        }
    }
}
