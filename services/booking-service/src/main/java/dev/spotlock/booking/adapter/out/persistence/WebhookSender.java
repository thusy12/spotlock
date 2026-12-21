package dev.spotlock.booking.adapter.out.persistence;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class WebhookSender {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final String master;
    private final Set<String> destinations;

    public WebhookSender(@Value("${SPOTLOCK_WEBHOOK_SECRET:}") String master,
                         @Value("${SPOTLOCK_WEBHOOK_URLS:}") String destinations) {
        this.master = master;
        this.destinations = Arrays.stream(destinations.split(",")).map(String::trim)
                .filter(value -> !value.isBlank()).collect(Collectors.toUnmodifiableSet());
    }

    public boolean permits(String endpoint) {
        if (master.length() < 32 || endpoint == null || !destinations.contains(endpoint)) {
            return false;
        }
        var uri = URI.create(endpoint);
        return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null
                && uri.getFragment() == null && uri.getQuery() == null;
    }

    public String signingKey(UUID tenant, UUID subscription) {
        return mac(master, "subscription/" + tenant + "/" + subscription);
    }

    static String signature(String secret, long seconds, String body) {
        return "t=" + seconds + ",v1=" + mac(secret, seconds + "." + body);
    }

    private static String mac(String key, String text) {
        try {
            var algorithm = Mac.getInstance("HmacSHA256");
            algorithm.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(algorithm.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    public boolean send(UUID tenant, UUID subscription, String endpoint, String body) {
        if (!permits(endpoint)) {
            return false;
        }
        var request = HttpRequest.newBuilder(URI.create(endpoint)).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("Spotlock-Signature", signature(signingKey(tenant, subscription), Instant.now().getEpochSecond(), body))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        try {
            return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() / 100 == 2;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException unavailable) {
            return false;
        }
    }
}
