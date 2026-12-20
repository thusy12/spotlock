package dev.spotlock.order.checkout;

import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import dev.spotlock.order.ticket.TicketSigner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import static java.nio.charset.StandardCharsets.UTF_8;

@RestController
@RequestMapping("/internal/confirmations/{tenant}/{order}")
class ConfirmationController {
    private final OrderStore orders;
    private final TicketSigner signer;
    private final String secret;

    ConfirmationController(OrderStore orders, TicketSigner signer,
                           @Value("${SPOTLOCK_NOTIFICATION_SECRET:}") String secret) {
        this.orders = orders;
        this.signer = signer;
        this.secret = secret;
    }

    @GetMapping
    ResponseEntity<Delivery> delivery(@PathVariable UUID tenant, @PathVariable UUID order,
            @RequestHeader(value = "X-Notification-Key", defaultValue = "") String key) {
        authorize(key);
        return orders.delivery(tenant, order).map(slot -> {
            var token = signer.guestToken(tenant, order, Instant.now().plus(24, ChronoUnit.HOURS));
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(new Delivery(slot.email(), slot.startsAt(), slot.endsAt(), token));
        }).orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delivered(@PathVariable UUID tenant, @PathVariable UUID order,
            @RequestHeader(value = "X-Notification-Key", defaultValue = "") String key) {
        authorize(key);
        orders.markDelivered(tenant, order);
    }

    @GetMapping("/{kind}")
    ResponseEntity<OrderStore.Notice> notice(@PathVariable UUID tenant, @PathVariable UUID order,
            @PathVariable OrderStore.NoticeKind kind, @RequestHeader(value = "X-Notification-Key", defaultValue = "") String key) {
        authorize(key);
        return orders.pendingNotice(tenant, order, kind)
                .map(body -> kind == OrderStore.NoticeKind.REMINDER
                        ? new OrderStore.Notice(body.email(), body.amount(), body.currency(), body.offline(),
                            signer.guestToken(tenant, order, Instant.now().plus(24, ChronoUnit.HOURS))) : body)
                .map(body -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/{kind}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void noticeDelivered(@PathVariable UUID tenant, @PathVariable UUID order, @PathVariable OrderStore.NoticeKind kind,
            @RequestHeader(value = "X-Notification-Key", defaultValue = "") String key) {
        authorize(key);
        orders.markNoticeDelivered(tenant, order, kind);
    }

    private void authorize(String key) {
        if (secret.isBlank() || secret.length() < 32 || !MessageDigest.isEqual(secret.getBytes(UTF_8), key.getBytes(UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    record Delivery(String email, Instant startsAt, Instant endsAt, String token) {}
}
