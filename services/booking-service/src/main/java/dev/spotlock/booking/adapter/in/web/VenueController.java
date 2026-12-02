package dev.spotlock.booking.adapter.in.web;

import java.net.URI;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import dev.spotlock.booking.adapter.out.persistence.VenueStore;
import dev.spotlock.booking.adapter.out.persistence.VenueStore.Venue;
import dev.spotlock.booking.config.TenantContext;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;

@SecurityRequirement(name = "bearer")
@RestController
@RequestMapping("/venues")
public class VenueController {
    private final VenueStore venues;

    public VenueController(VenueStore venues) {
        this.venues = venues;
    }

    @GetMapping
    List<Venue> list(@AuthenticationPrincipal Jwt jwt) {
        return venues.list(tenantId(jwt));
    }

    @GetMapping("/{id}")
    Venue find(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return venues.find(tenantId(jwt), id).orElseThrow(VenueController::venueNotFound);
    }

    @PostMapping
    ResponseEntity<Venue> create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody VenueInput input) {
        validateTimeZone(input.timeZone());
        Venue venue = venues.create(tenantId(jwt), input.name(), input.address(), input.timeZone())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found."));
        return ResponseEntity.created(URI.create("/venues/" + venue.id())).body(venue);
    }

    @PutMapping("/{id}")
    Venue update(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @Valid @RequestBody VenueInput input) {
        validateTimeZone(input.timeZone());
        return venues.update(tenantId(jwt), id, input.name(), input.address(), input.timeZone())
                .orElseThrow(VenueController::venueNotFound);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        if (!venues.delete(tenantId(jwt), id)) {
            throw venueNotFound();
        }
        return ResponseEntity.noContent().build();
    }

    private static UUID tenantId(Jwt jwt) {
        return TenantContext.from(jwt)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN))
                .tenantId();
    }

    private static void validateTimeZone(String timeZone) {
        if (!ZoneId.getAvailableZoneIds().contains(timeZone)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use an IANA time zone, such as Asia/Colombo.");
        }
    }

    private static ResponseStatusException venueNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Venue not found.");
    }

    record VenueInput(@NotBlank String name, @NotBlank String address, @NotBlank String timeZone) {}
}
