package dev.spotlock.booking.adapter.out.persistence;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class AdmissionCheck {
    private final JdbcTemplate jdbc;
    private final NimbusJwtDecoder decoder;

    AdmissionCheck(JdbcTemplate jdbc, @Value("${SPOTLOCK_ADMISSION_SECRET:}") String secret) {
        this.jdbc = jdbc;
        byte[] key = secret.getBytes(StandardCharsets.UTF_8);
        decoder = key.length < 32 ? null :
                NimbusJwtDecoder.withSecretKey(new SecretKeySpec(key, "HmacSHA256")).build();
    }

    // Resolve the real offering even when the caller uses the ordinary hold URL.
    record Admission(UUID visitor, UUID sale) {}

    Admission verify(UUID tenant, UUID slot, int quantity, UUID requested, String pass) {
        var targets = jdbc.query("""
                SELECT o.id, CASE WHEN o.sale_ends_at > clock_timestamp() THEN o.sale_id END
                FROM slot s JOIN offering o ON o.tenant_id = s.tenant_id AND o.id = s.offering_id
                WHERE s.tenant_id = ? AND s.id = ? AND o.status = 'PUBLISHED' FOR SHARE OF o
                """, (rs, i) -> new Target(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)), tenant, slot);
        if (targets.isEmpty()) {
            throw new HoldStore.Rejected(HoldStore.Reason.SLOT_NOT_FOUND);
        }
        Target target = targets.getFirst();
        if (target.sale() == null && requested == null && pass == null) {
            return null;
        }
        if (decoder == null || pass == null || target.sale() == null
                || (requested != null && !requested.equals(target.sale()))) {
            throw denied();
        }
        try {
            var jwt = decoder.decode(pass);
            if (!"https://waiting-room.spotlock.invalid".equals(jwt.getClaimAsString("iss"))
                    || jwt.getAudience() == null || !jwt.getAudience().contains("spotlock-holds")
                    || jwt.getExpiresAt() == null || !jwt.getExpiresAt().isAfter(Instant.now())
                    || !tenant.toString().equals(jwt.getClaimAsString("tenant"))
                    || !target.offering().toString().equals(jwt.getClaimAsString("offering"))
                    || !target.sale().toString().equals(jwt.getClaimAsString("sale"))
                    || !(jwt.getClaim("limit") instanceof Number limit) || quantity > limit.intValue()
                    || jwt.getSubject() == null) {
                throw denied();
            }
            return new Admission(UUID.fromString(jwt.getSubject()), target.sale());
        } catch (JwtException | IllegalArgumentException invalid) {
            throw denied();
        }
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "A valid admission pass is required for this sale.");
    }

    private record Target(UUID offering, UUID sale) {}
}
