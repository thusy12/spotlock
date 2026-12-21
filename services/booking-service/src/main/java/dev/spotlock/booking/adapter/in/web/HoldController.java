package dev.spotlock.booking.adapter.in.web;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import dev.spotlock.booking.adapter.out.persistence.HoldStore;
import dev.spotlock.booking.adapter.out.persistence.HoldStore.Hold;

@RestController
public class HoldController {
    private final HoldStore holds;

    public HoldController(HoldStore holds) {
        this.holds = holds;
    }

    @PostMapping({"/public/{tenantSlug}/holds", "/public/{tenantSlug}/sales/{sale}/holds"})
    ResponseEntity<Hold> reserve(@PathVariable String tenantSlug,
                                 @PathVariable(required = false) UUID sale,
                                 @RequestHeader(value = "X-Admission-Token", required = false) String pass,
                                 @RequestHeader("Idempotency-Key") String key,
                                 @Valid @RequestBody HoldInput input) {
        if (key.isBlank() || key.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use an idempotency key of 1 to 128 characters.");
        }
        if ((input.quantity() == null) == (input.seatIds() == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provide a quantity or exactly one seat ID.");
        }
        try {
            Hold hold = holds.reserve(tenantSlug, input.slotId(), input.quantity() == null ? 1 : input.quantity(),
                    key, input.seatIds() == null ? null : input.seatIds().getFirst(), sale, pass);
            return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                    .body(hold);
        } catch (HoldStore.Rejected rejected) {
            throw switch (rejected.reason()) {
                case REDIS_UNAVAILABLE -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "Seat reservations are temporarily unavailable.");
                case SLOT_NOT_FOUND -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Slot not found.");
                case SLOT_UNAVAILABLE -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "The requested seat or quantity is no longer available for this slot.");
                case KEY_REUSED -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "This idempotency key has already been used for a different hold request.");
            };
        }
    }

    record HoldInput(@NotNull UUID slotId, @Positive Integer quantity,
                     @Size(min = 1, max = 1) List<@NotBlank @Size(max = 128) String> seatIds) {}
}
