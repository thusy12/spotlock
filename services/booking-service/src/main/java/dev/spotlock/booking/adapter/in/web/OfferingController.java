package dev.spotlock.booking.adapter.in.web;

import java.math.BigDecimal;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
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

import dev.spotlock.booking.adapter.out.persistence.OfferingStore;
import dev.spotlock.booking.adapter.out.persistence.OfferingStore.Offering;
import dev.spotlock.booking.adapter.out.persistence.OfferingStore.PriceTier;
import dev.spotlock.booking.adapter.out.persistence.OfferingStore.Seat;
import dev.spotlock.booking.adapter.out.persistence.OfferingStore.Status;
import dev.spotlock.booking.adapter.out.persistence.OfferingStore.Type;
import dev.spotlock.booking.config.TenantContext;
import dev.spotlock.booking.domain.Money;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;

@SecurityRequirement(name = "bearer")
@RestController
@RequestMapping("/offerings")
public class OfferingController {
    private final OfferingStore offerings;

    public OfferingController(OfferingStore offerings) {
        this.offerings = offerings;
    }

    @GetMapping
    List<Offering> list(@AuthenticationPrincipal Jwt jwt) {
        return offerings.list(tenantId(jwt));
    }

    @GetMapping("/{id}")
    Offering find(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return offerings.find(tenantId(jwt), id).orElseThrow(OfferingController::notFound);
    }

    @PostMapping
    ResponseEntity<Offering> create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody OfferingInput input) {
        Offering offering = offerings.create(tenantId(jwt), toOffering(UUID.randomUUID(), input))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Venue not found."));
        return ResponseEntity.created(URI.create("/offerings/" + offering.id())).body(offering);
    }

    @PutMapping("/{id}")
    Offering update(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @Valid @RequestBody OfferingInput input) {
        return offerings.update(tenantId(jwt), toOffering(id, input)).orElseThrow(OfferingController::notFound);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        if (!offerings.delete(tenantId(jwt), id)) {
            throw notFound();
        }
        return ResponseEntity.noContent().build();
    }

    private static Offering toOffering(UUID id, OfferingInput input) {
        if (input.maxPerOrder() > input.capacity()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Max per order cannot exceed capacity.");
        }
        if (input.bookingOpensAt() != null && input.bookingClosesAt() != null
                && !input.bookingClosesAt().isAfter(input.bookingOpensAt())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Booking must close after it opens.");
        }
        List<PriceTier> tiers;
        try {
            tiers = input.priceTiers().stream()
                    .map(tier -> new PriceTier(tier.name().trim(), new Money(tier.amount(), tier.currency())))
                    .toList();
        } catch (ArithmeticException | IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Use a valid currency and a nonnegative price with at most two decimal places.");
        }
        return new Offering(id, input.venueId(), input.type(), input.name(),
                input.description() == null ? "" : input.description(), input.durationMinutes(),
                input.capacity(), input.maxPerOrder(), input.status() == null ? Status.DRAFT : input.status(),
                tiers, input.cancellationPolicy(), input.bookingOpensAt(), input.bookingClosesAt(),
                Boolean.TRUE.equals(input.waitlistEnabled()), importSeats(input, tiers));
    }

    private static List<Seat> importSeats(OfferingInput input, List<PriceTier> tiers) {
        if (input.type() != Type.SEATED_EVENT) {
            if (input.seatMap() != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only seated events accept a seat map.");
            }
            return null;
        }
        if (Boolean.TRUE.equals(input.waitlistEnabled())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Waitlists require quantity-based inventory.");
        }
        if (input.seatMap() == null || input.seatMap().size() != input.capacity()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provide one seat per place in capacity.");
        }
        var zones = new HashSet<String>();
        for (PriceTier tier : tiers) {
            if (!zones.add(tier.name())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Price zone names must be unique.");
            }
        }
        List<Seat> seats = input.seatMap().stream().map(SeatInput::toSeat).toList();
        validateSeats(seats, zones);
        return seats;
    }

    private static void validateSeats(List<Seat> seats, Set<String> zones) {
        record Position(String section, String row, int number) {}
        var ids = new HashSet<String>();
        var positions = new HashSet<Position>();
        for (Seat seat : seats) {
            if (!ids.add(seat.id()) || !positions.add(new Position(seat.section(), seat.row(), seat.number()))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duplicate seat ID or position.");
            }
            if (!zones.contains(seat.zone())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Each zone must match a price tier.");
            }
        }
    }

    private static UUID tenantId(Jwt jwt) {
        return TenantContext.from(jwt).orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN)).tenantId();
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Offering or venue not found.");
    }

    record OfferingInput(@NotNull UUID venueId, @NotNull Type type, @NotBlank String name,
                         String description, @Positive int durationMinutes, @Positive int capacity,
                         @Positive int maxPerOrder, Status status, @NotEmpty List<@NotNull @Valid TierInput> priceTiers,
                         String cancellationPolicy, OffsetDateTime bookingOpensAt, OffsetDateTime bookingClosesAt,
                         Boolean waitlistEnabled, List<@NotNull @Valid SeatInput> seatMap) {}

    record SeatInput(@NotBlank @Size(max = 128) String id, @NotBlank String section, @NotBlank String row,
                     @Positive int number, @NotBlank String zone, Boolean accessible) {
        Seat toSeat() {
            return new Seat(id.strip(), section.strip(), row.strip(), number, zone.strip(), Boolean.TRUE.equals(accessible));
        }
    }

    record TierInput(@NotBlank String name, @NotNull BigDecimal amount, @NotBlank String currency) {}
}
