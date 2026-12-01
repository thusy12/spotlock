package dev.spotlock.booking.adapter.in.web;

import java.util.UUID;

import jakarta.validation.Valid;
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

    @PostMapping("/public/{tenantSlug}/holds")
    ResponseEntity<Hold> reserve(@PathVariable String tenantSlug,
                                 @RequestHeader("Idempotency-Key") String key,
                                 @Valid @RequestBody HoldInput input) {
        if (key.isBlank() || key.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use an idempotency key of 1 to 128 characters.");
        }
        try {
            return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                    .body(holds.reserve(tenantSlug, input.slotId(), input.quantity(), key));
        } catch (HoldStore.Rejected rejected) {
            throw switch (rejected.reason()) {
                case SLOT_NOT_FOUND -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Slot not found.");
                case SLOT_UNAVAILABLE -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "The requested quantity is no longer available for this slot.");
                case KEY_REUSED -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "This idempotency key has already been used for a different hold request.");
            };
        }
    }

    record HoldInput(@NotNull UUID slotId, @NotNull @Positive Integer quantity) {}
}
