package dev.spotlock.notification;

import java.time.Instant;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
class BookingClient {
    private static final String OFFERS = "/internal/notifications/{tenant}/offers/{id}";
    private final RestClient client;

    BookingClient(@Value("${spotlock.booking-url}") String url, @Value("${spotlock.secret}") String secret) {
        client = OrderClient.internalClient(url, secret);
    }

    Session session(UUID tenant, UUID slot) {
        return client.get().uri("/internal/notifications/{tenant}/sessions/{slot}", tenant, slot)
                .retrieve().body(Session.class);
    }

    Offer pending(UUID tenant, UUID id) {
        return client.get().uri(OFFERS, tenant, id).retrieve().body(Offer.class);
    }

    void delivered(UUID tenant, UUID id) {
        client.post().uri(OFFERS, tenant, id).retrieve().toBodilessEntity();
    }

    record Session(String business, String colour, String logo, String activity, Instant startsAt, String zone) {}
    record Offer(String email, String slug, UUID offeringId, UUID slotId, int quantity, Instant expiresAt, UUID token) {}
}
