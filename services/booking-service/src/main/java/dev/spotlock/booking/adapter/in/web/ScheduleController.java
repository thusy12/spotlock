package dev.spotlock.booking.adapter.in.web;

import java.time.Instant;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import dev.spotlock.booking.adapter.out.persistence.ScheduleStore;
import dev.spotlock.booking.config.TenantContext;
import dev.spotlock.booking.domain.ScheduleDefinition;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;

@SecurityRequirement(name = "bearer")
@RestController
public class ScheduleController {
    private final ScheduleStore schedules;

    public ScheduleController(ScheduleStore schedules) {
        this.schedules = schedules;
    }

    @PutMapping("/offerings/{id}/schedule")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void replace(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestBody ScheduleDefinition definition) {
        var tenant = TenantContext.from(jwt).orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        if (!schedules.replace(tenant.tenantId(), id, definition, Instant.now())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Offering not found.");
        }
    }
}
