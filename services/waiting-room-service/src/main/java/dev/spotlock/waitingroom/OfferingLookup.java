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

    long sold(UUID sale, String token) {
        try {
            Long sold = booking.get().uri("/internal/sales/{sale}/sold", sale)
                    .headers(headers -> headers.setBearerAuth(token)).retrieve().body(Long.class);
            if (sold != null) {
                return sold;
            }
        } catch (RestClientException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Cannot read sale totals.");
        }
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Missing sale total.");
    }

    void bind(Sale sale, String token, boolean remove) {
        try {
            var request = remove ? booking.delete() : booking.put();
            request.uri("/internal/offerings/{offering}/sales/{sale}?opensAt={opens}",
                            sale.offeringId(), sale.id(), sale.opensAt().toEpochMilli())
                    .headers(headers -> headers.setBearerAuth(token)).retrieve().toBodilessEntity();
        } catch (HttpClientErrorException.Conflict conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Another sale is active for this offering.");
        } catch (RestClientException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Cannot update the sale. Retry with the same key.");
        }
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
