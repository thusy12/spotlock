package dev.spotlock.notification;

import java.time.Instant;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
class OrderClient {
    private static final String PATH = "/internal/confirmations/{tenant}/{order}";
    private final RestClient client;

    OrderClient(@Value("${spotlock.order-url}") String url, @Value("${spotlock.secret}") String secret) {
        if (secret.isBlank() || secret.length() < 32) {
            throw new IllegalArgumentException("Configure a notification secret of at least 32 characters");
        }
        client = internalClient(url, secret);
    }

    static RestClient internalClient(String url, String secret) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(5000);
        return RestClient.builder().baseUrl(url).requestFactory(factory)
                .defaultHeader("X-Notification-Key", secret).build();
    }

    Delivery pending(UUID tenant, UUID order) {
        return client.get().uri(PATH, tenant, order).retrieve().body(Delivery.class);
    }

    void delivered(UUID tenant, UUID order) {
        client.post().uri(PATH, tenant, order).retrieve().toBodilessEntity();
    }

    Notice pending(UUID tenant, UUID order, Kind kind) {
        return client.get().uri(PATH + "/{kind}", tenant, order, kind).retrieve().body(Notice.class);
    }

    void delivered(UUID tenant, UUID order, Kind kind) {
        client.post().uri(PATH + "/{kind}", tenant, order, kind).retrieve().toBodilessEntity();
    }

    enum Kind { CANCELLATION, REFUND, REMINDER }
    record Notice(String email, java.math.BigDecimal amount, String currency, boolean offline, String token) {
        Notice(String email, java.math.BigDecimal amount, String currency) {
            this(email, amount, currency, false, null);
        }
    }
    record Delivery(String email, Instant startsAt, Instant endsAt, String token) {}
}
