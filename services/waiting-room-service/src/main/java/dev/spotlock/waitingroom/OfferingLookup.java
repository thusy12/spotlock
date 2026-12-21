package dev.spotlock.waitingroom;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Component
class OfferingLookup {
    private final RestClient booking;

    OfferingLookup(RestClient.Builder builder, @Value("${SPOTLOCK_BOOKING_URL:http://localhost:8082}") String url) {
        booking = builder.baseUrl(url).build();
    }

    void requireOwned(UUID offering, String token) {
        try {
            booking.get().uri("/offerings/{id}", offering).headers(headers -> headers.setBearerAuth(token))
                    .retrieve().toBodilessEntity();
        } catch (HttpClientErrorException.NotFound missing) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Offering not found.");
        } catch (RestClientException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Cannot verify the offering.");
        }
    }
}
