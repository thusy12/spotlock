package dev.spotlock.order.checkout;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import dev.spotlock.order.ticket.TicketSigner;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class CancellationController {
    private final TicketSigner signer;
    private final CancellationStore cancellations;

    CancellationController(TicketSigner signer, CancellationStore cancellations) {
        this.signer = signer;
        this.cancellations = cancellations;
    }

    @GetMapping("/public/orders/{id}/cancel")
    ResponseEntity<CancellationStore.Quote> preview(@PathVariable UUID id,
            @RequestHeader(value = "X-Order-Token", required = false) String token) {
        return response(cancellations.preview(tenant(token, id), id));
    }

    @PostMapping("/public/orders/{id}/cancel")
    ResponseEntity<CancellationStore.Quote> cancel(@PathVariable UUID id,
            @RequestHeader(value = "X-Order-Token", required = false) String token,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody Confirmation confirmation) {
        var tenant = tenant(token, id);
        if (key == null || key.isBlank() || key.length() > 128 || confirmation.expectedRefund() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply a request key and expected refund.");
        }
        return response(cancellations.cancel(tenant, id, confirmation.expectedRefund()));
    }

    private UUID tenant(String token, UUID id) {
        return signer.guestTenant(token, id, Instant.now())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found."));
    }

    private ResponseEntity<CancellationStore.Quote> response(CancellationStore.Quote quote) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(quote);
    }

    record Confirmation(BigDecimal expectedRefund) {}
}
