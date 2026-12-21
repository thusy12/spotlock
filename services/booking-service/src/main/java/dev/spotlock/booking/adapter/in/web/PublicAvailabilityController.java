package dev.spotlock.booking.adapter.in.web;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import dev.spotlock.booking.adapter.out.persistence.PublicAvailabilityStore;
import dev.spotlock.booking.adapter.out.persistence.PublicAvailabilityStore.Availability;
import dev.spotlock.booking.adapter.out.persistence.PublicAvailabilityStore.PublishedOffering;

@RestController
@RequestMapping("/public/{tenantSlug}")
public class PublicAvailabilityController {
    private final PublicAvailabilityStore store;

    public PublicAvailabilityController(PublicAvailabilityStore store) {
        this.store = store;
    }

    @GetMapping("/slots/{slot}/seats")
    ResponseEntity<PublicAvailabilityStore.SeatMap> seats(@PathVariable String tenantSlug, @PathVariable UUID slot) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(store.seats(tenantSlug, slot)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Seat map not found.")));
    }

    @GetMapping("/offerings")
    List<PublishedOffering> list(@PathVariable String tenantSlug) {
        return store.publishedOfferings(tenantSlug)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found."));
    }

    @GetMapping("/offerings/{id}/availability")
    ResponseEntity<Availability> availability(
            @PathVariable String tenantSlug,
            @PathVariable UUID id,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to) {
        if (!to.isAfter(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The end must be after the start.");
        }

        var availability = store.availability(tenantSlug, id, from.toInstant(), to.toInstant(), Instant.now())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Offering not found."));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(availability);
    }
}
