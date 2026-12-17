package dev.spotlock.order.checkout;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
class BookingHoldClient {
    private final RestClient booking;
    private final RestClient identity;
    private final String clientSecret;

    BookingHoldClient(@Value("${spotlock.booking.url}") String bookingUrl,
                      @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer,
                      @Value("${spotlock.booking.client-secret}") String clientSecret) {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var requests = new JdkClientHttpRequestFactory(http);
        requests.setReadTimeout(Duration.ofSeconds(3));
        this.booking = RestClient.builder().baseUrl(bookingUrl).requestFactory(requests).build();
        this.identity = RestClient.builder().baseUrl(issuer).requestFactory(requests).build();
        this.clientSecret = clientSecret;
    }

    Hold find(UUID id) {
        String accessToken = accessToken();
        try {
            Hold hold = booking.get().uri("/internal/holds/{id}", id)
                    .headers(headers -> headers.setBearerAuth(accessToken)).retrieve().body(Hold.class);
            if (hold == null) {
                throw new CheckoutException(CheckoutException.Reason.BOOKING_UNAVAILABLE);
            }
            return hold;
        } catch (HttpClientErrorException.NotFound exception) {
            throw new CheckoutException(CheckoutException.Reason.HOLD_UNAVAILABLE);
        } catch (RestClientException exception) {
            throw new CheckoutException(CheckoutException.Reason.BOOKING_UNAVAILABLE);
        }
    }

    private String accessToken() {
        if (clientSecret.isBlank()) {
            throw new CheckoutException(CheckoutException.Reason.BOOKING_UNAVAILABLE);
        }
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "client_credentials");
        try {
            Token token = identity.post().uri("/protocol/openid-connect/token")
                    .headers(headers -> headers.setBasicAuth("order-service", clientSecret))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form).retrieve().body(Token.class);
            if (token == null || token.value() == null || token.value().isBlank()) {
                throw new CheckoutException(CheckoutException.Reason.BOOKING_UNAVAILABLE);
            }
            return token.value();
        } catch (RestClientException exception) {
            throw new CheckoutException(CheckoutException.Reason.BOOKING_UNAVAILABLE);
        }
    }

    record Token(@JsonProperty("access_token") String value) {}
    record Hold(UUID tenantId, UUID slotId, int quantity, int maxPerOrder, Instant expiresAt, List<PriceTier> priceTiers,
                Instant startsAt, Instant endsAt, String cancellationPolicy) {
        Hold(UUID tenantId, UUID slotId, int quantity, int maxPerOrder, Instant expiresAt, List<PriceTier> tiers,
             Instant startsAt, Instant endsAt) {
            this(tenantId, slotId, quantity, maxPerOrder, expiresAt, tiers, startsAt, endsAt, null);
        }

        Hold(UUID tenantId, UUID slotId, int quantity, int maxPerOrder, Instant expiresAt, List<PriceTier> tiers) {
            this(tenantId, slotId, quantity, maxPerOrder, expiresAt, tiers, null, null);
        }
    }
    record PriceTier(String name, Price price) {}
    record Price(BigDecimal amount, String currency) {}
}
