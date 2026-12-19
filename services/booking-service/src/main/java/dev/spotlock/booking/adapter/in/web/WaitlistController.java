package dev.spotlock.booking.adapter.in.web;

import java.util.UUID;

import dev.spotlock.booking.adapter.out.persistence.HoldStore;
import dev.spotlock.booking.adapter.out.persistence.WaitlistStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class WaitlistController {
    private final WaitlistStore waitlist;

    WaitlistController(WaitlistStore waitlist) {
        this.waitlist = waitlist;
    }

    @PostMapping("/public/{tenantSlug}/waitlist")
    ResponseEntity<Void> join(@PathVariable String tenantSlug, @RequestHeader("Idempotency-Key") String key,
                              @Valid @RequestBody Join input) {
        validate(key);
        waitlist.join(tenantSlug, input.slotId(), input.quantity(), input.email(), key);
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping("/public/waitlist-offers/{id}")
    ResponseEntity<WaitlistStore.Offer> preview(@PathVariable UUID id, @RequestParam String tenantSlug,
                                               @RequestHeader("X-Offer-Token") UUID token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(waitlist.preview(tenantSlug, id, token));
    }

    @PostMapping("/public/waitlist-offers/{id}/accept")
    ResponseEntity<HoldStore.Hold> accept(@PathVariable UUID id, @RequestParam String tenantSlug,
                                          @RequestHeader("X-Offer-Token") UUID token,
                                          @RequestHeader("Idempotency-Key") String key) {
        validate(key);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(waitlist.accept(tenantSlug, id, token));
    }

    private static void validate(String key) {
        if (key.isBlank() || key.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply a request key of 1 to 128 characters.");
        }
    }

    record Join(@NotNull UUID slotId, @Positive int quantity, @NotBlank @Size(max = 254) @Email String email) {}
}
