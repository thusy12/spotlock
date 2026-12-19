package dev.spotlock.booking.adapter.in.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

import dev.spotlock.booking.adapter.out.persistence.NotificationStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/internal/notifications/{tenant}")
class NotificationController {
    private final String secret;
    private final NotificationStore store;

    NotificationController(NotificationStore store, @Value("${SPOTLOCK_NOTIFICATION_SECRET:}") String secret) {
        this.store = store;
        this.secret = secret;
    }

    @GetMapping("/sessions/{slot}")
    ResponseEntity<NotificationStore.Session> session(@PathVariable UUID tenant, @PathVariable UUID slot,
            @RequestHeader(value = "X-Notification-Key", defaultValue = "") String key) {
        authorize(key);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(store.session(tenant, slot)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
    }

    @GetMapping("/offers/{id}")
    ResponseEntity<NotificationStore.Offer> pending(@PathVariable UUID tenant, @PathVariable UUID id,
            @RequestHeader(value = "X-Notification-Key", defaultValue = "") String key) {
        authorize(key);
        return store.pending(tenant, id).map(offer -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(offer))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/offers/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delivered(@PathVariable UUID tenant, @PathVariable UUID id,
            @RequestHeader(value = "X-Notification-Key", defaultValue = "") String key) {
        authorize(key);
        store.delivered(tenant, id);
    }

    private void authorize(String key) {
        if (secret.isBlank() || secret.length() < 32 || !MessageDigest.isEqual(
                secret.getBytes(StandardCharsets.UTF_8), key.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }
}
