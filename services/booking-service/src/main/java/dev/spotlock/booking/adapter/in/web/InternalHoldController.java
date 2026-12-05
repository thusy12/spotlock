package dev.spotlock.booking.adapter.in.web;

import java.util.UUID;

import dev.spotlock.booking.adapter.out.persistence.CheckoutHoldStore;
import dev.spotlock.booking.adapter.out.persistence.CheckoutHoldStore.CheckoutHold;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class InternalHoldController {
    private final CheckoutHoldStore holds;

    InternalHoldController(CheckoutHoldStore holds) {
        this.holds = holds;
    }

    @GetMapping("/internal/holds/{id}")
    CheckoutHold find(@PathVariable UUID id) {
        return holds.findActive(id).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Active hold not found."));
    }
}
