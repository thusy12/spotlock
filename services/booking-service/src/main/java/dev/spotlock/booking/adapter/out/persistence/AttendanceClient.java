package dev.spotlock.booking.adapter.out.persistence;

import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class AttendanceClient {
    private final RestClient client;

    public AttendanceClient(@Value("${SPOTLOCK_AI_URL:http://localhost:8085}") String base) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1500);
        factory.setReadTimeout(4000);
        client = RestClient.builder().baseUrl(base).requestFactory(factory).build();
    }

    public record Estimate(UUID entryId, double attendance, String version) {}

    public List<Estimate> estimates(UUID slot, String token) {
        try {
            var rows = client.get().uri("/internal/waitlist-estimates?slotId={slot}", slot)
                    .headers(headers -> headers.setBearerAuth(token))
                    .retrieve().body(Estimate[].class);
            return rows == null ? List.of() : List.of(rows);
        } catch (RestClientException unavailable) {
            return List.of();
        }
    }
}
