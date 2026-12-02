package dev.spotlock.booking.adapter.in.web;

import java.time.ZoneId;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import dev.spotlock.booking.config.TenantContext;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;

@SecurityRequirement(name = "bearer")
@RestController
@Transactional
public class TenantController {
    private static final RowMapper<Tenant> TENANT = (row, index) -> new Tenant(
            row.getObject("id", UUID.class), row.getString("slug"), row.getString("name"),
            row.getString("country"), row.getString("currency"), row.getString("time_zone"));

    private final JdbcTemplate jdbc;

    public TenantController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostMapping("/tenants")
    @ResponseStatus(HttpStatus.CREATED)
    public Tenant create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody TenantInput input) {
        if (!ZoneId.getAvailableZoneIds().contains(input.timeZone())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use an IANA time zone, such as Asia/Colombo.");
        }
        UUID tenantId = scope(jwt);
        try {
            return jdbc.queryForObject("""
                    INSERT INTO tenant (id, slug, name, country, currency, time_zone)
                    VALUES (?, ?, ?, ?, ?, ?)
                    RETURNING id, slug, name, country, currency, time_zone
                    """, TENANT, tenantId, input.slug(), input.name(), input.country(), input.currency(), input.timeZone());
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This business or slug already exists.", exception);
        }
    }

    @GetMapping("/tenant")
    public Tenant get(@AuthenticationPrincipal Jwt jwt) {
        return jdbc.query("""
                SELECT id, slug, name, country, currency, time_zone FROM tenant WHERE id = ?
                """, TENANT, scope(jwt)).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found."));
    }

    private UUID scope(Jwt jwt) {
        UUID tenantId = TenantContext.from(jwt)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN))
                .tenantId();
        jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenantId.toString());
        return tenantId;
    }

    record TenantInput(
            @NotBlank @Pattern(regexp = "[a-z0-9]+(-[a-z0-9]+)*") String slug,
            @NotBlank String name,
            @NotBlank @Pattern(regexp = "[A-Z]{2}") String country,
            @NotBlank @Pattern(regexp = "[A-Z]{3}") String currency,
            @NotBlank String timeZone) {}

    record Tenant(UUID id, String slug, String name, String country, String currency, String timeZone) {}
}
