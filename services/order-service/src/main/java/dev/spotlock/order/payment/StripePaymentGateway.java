package dev.spotlock.order.payment;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
class StripePaymentGateway implements PaymentGateway {
    private static final Set<String> ZERO_DECIMAL = Set.of(
            "BIF", "CLP", "DJF", "GNF", "JPY", "KMF", "KRW", "MGA", "PYG", "RWF", "UGX",
            "VND", "VUV", "XAF", "XOF", "XPF");
    private final RestClient stripe;
    private final String key;

    StripePaymentGateway(@Value("${spotlock.stripe.test-key}") String key,
                         @Value("${spotlock.stripe.base-url}") String baseUrl) {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var requests = new JdkClientHttpRequestFactory(client);
        requests.setReadTimeout(Duration.ofSeconds(5));
        this.stripe = RestClient.builder().baseUrl(baseUrl).requestFactory(requests).build();
        this.key = key;
    }

    @Override
    public Intent createIntent(UUID orderId, BigDecimal total, String currency) {
        if (!key.startsWith("sk_test_") && !key.startsWith("rk_test_")) {
            throw new Unavailable();
        }

        var form = new LinkedMultiValueMap<String, String>();
        form.add("amount", Long.toString(minorUnits(total, currency)));
        form.add("currency", currency.toLowerCase(Locale.ROOT));
        form.add("payment_method_types[]", "card");
        form.add("metadata[order_id]", orderId.toString());

        try {
            var result = stripe.post().uri("/v1/payment_intents")
                    .headers(headers -> headers.setBearerAuth(key))
                    .header("Idempotency-Key", orderId.toString())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form).retrieve().body(StripeIntent.class);
            if (result == null || !Boolean.FALSE.equals(result.liveMode())
                    || result.id() == null || result.id().isBlank()
                    || result.clientSecret() == null || result.clientSecret().isBlank()) {
                throw new Unavailable();
            }
            return new Intent(result.id(), result.clientSecret());
        } catch (RestClientException exception) {
            throw new Unavailable();
        }
    }

    private static long minorUnits(BigDecimal total, String currency) {
        try {
            // Stripe requires ISK and UGX charges to be whole units encoded with two decimals.
            var amount = ("ISK".equals(currency) || "UGX".equals(currency)) ? total.setScale(0) : total;
            int decimals = ZERO_DECIMAL.contains(currency) && !"UGX".equals(currency) ? 0 : 2;
            return amount.movePointRight(decimals).longValueExact();
        } catch (ArithmeticException exception) {
            throw new InvalidAmount();
        }
    }

    record StripeIntent(String id, @JsonProperty("client_secret") String clientSecret,
                        @JsonProperty("livemode") Boolean liveMode) {}
}
