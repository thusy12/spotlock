package dev.spotlock.order.payment;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import static java.nio.charset.StandardCharsets.UTF_8;

@RestController
class StripeWebhook {
    private final String secret;
    private final JsonMapper json;
    private final PaymentConfirmation payments;

    StripeWebhook(@Value("${spotlock.stripe.webhook-secret}") String secret, JsonMapper json,
                  PaymentConfirmation payments) {
        this.secret = secret;
        this.json = json;
        this.payments = payments;
    }

    @PostMapping("/webhooks/stripe")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void receive(@RequestHeader("Stripe-Signature") String header, @RequestBody byte[] body) {
        if (secret.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        try {
            verify(header, body);
            var event = json.readTree(body);
            var type = event.path("type").asString("");
            boolean failed = "payment_intent.payment_failed".equals(type);
            if (!failed && !"payment_intent.succeeded".equals(type)) {
                return;
            }
            var intent = event.path("data").path("object");
            var amount = intent.path(failed ? "amount" : "amount_received");
            var id = event.path("id").asString("");
            var payment = intent.path("id").asString("");
            var currency = intent.path("currency").asString("");
            if (!event.path("livemode").isBoolean() || event.path("livemode").asBoolean()
                    || !intent.path("livemode").isBoolean() || intent.path("livemode").asBoolean()
                    || !(failed ? "requires_payment_method" : "succeeded").equals(intent.path("status").asString(""))
                    || !id.startsWith("evt_") || !payment.startsWith("pi_")
                    || !currency.matches("[a-z]{3}") || !amount.isIntegralNumber() || !amount.canConvertToLong()) {
                throw new IllegalArgumentException();
            }
            var order = UUID.fromString(intent.path("metadata").path("order_id").asString(""));
            payments.process(id, order, payment, currency, amount.asLong(), failed);
        } catch (IllegalArgumentException | JacksonException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Stripe webhook.");
        }
    }

    private void verify(String header, byte[] body) {
        var parts = header.split(",");
        long now = Instant.now().getEpochSecond();
        long timestamp = 0;
        for (String part : parts) {
            if (part.startsWith("t=")) {
                timestamp = Long.parseLong(part.substring(2));
            }
        }
        if (timestamp < now - 300 || timestamp > now + 300) {
            throw new IllegalArgumentException();
        }
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(UTF_8));
            var expected = mac.doFinal(body);
            for (String part : parts) {
                if (part.startsWith("v1=") && MessageDigest.isEqual(expected, HexFormat.of().parseHex(part.substring(3)))) {
                    return;
                }
            }
            throw new IllegalArgumentException();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
