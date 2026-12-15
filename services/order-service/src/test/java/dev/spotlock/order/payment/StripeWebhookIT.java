package dev.spotlock.order.payment;

import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.Executors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest(properties = {"spotlock.stripe.webhook-secret=whsec_fixture", "spotlock.outbox.enabled=false"})
@Testcontainers
class StripeWebhookIT {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired StripeWebhook webhook;
    @Autowired JdbcTemplate jdbc;

    private final UUID order = UUID.randomUUID();
    private String body;

    @BeforeEach
    void createPendingOrder() {
        jdbc.update("""
                INSERT INTO checkout_order (id, tenant_id, hold_id, slot_id, hold_expires_at, status,
                    customer_name, customer_email, currency, subtotal, fees, total, tier_snapshot, payment_intent_id)
                VALUES (?, gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), now() + interval '5 minutes',
                    'PENDING_PAYMENT', 'Ada', 'ada@example.com', 'LKR', 25, 0, 25, '[{"quantity":2}]', ?)
                """, order, "pi_" + order);
        body = """
                {"id":"evt_%1$s","type":"payment_intent.succeeded","livemode":false,
                 "data":{"object":{"id":"pi_%1$s","livemode":false,"status":"succeeded","currency":"lkr",
                 "amount_received":2500,"metadata":{"order_id":"%1$s"}}}}
                """.formatted(order);
    }

    @Test
    void rejectsInvalidPayloadsAndLivePayments() throws Exception {
        assertThat(deliver("{")).isEqualTo(400);
        assertThat(deliver(body.replace("false", "true"))).isEqualTo(400);
        assertThat(deliver(body.replace("\"succeeded\"", "\"processing\""))).isEqualTo(400);
        assertPendingAndUnprocessed();
    }

    @Test
    void rejectsUnlinkedIntentAndCurrencyMismatch() throws Exception {
        assertThat(deliver(body.replace("pi_" + order, "pi_" + UUID.randomUUID()))).isEqualTo(409);
        assertThat(deliver(body.replace("lkr", "usd"))).isEqualTo(409);
        assertPendingAndUnprocessed();
    }

    @Test
    void leavesLatePaymentRetryable() throws Exception {
        jdbc.update("UPDATE checkout_order SET hold_expires_at = now() - interval '1 minute' WHERE id = ?", order);
        assertThat(deliver(body)).isEqualTo(409);
        assertPendingAndUnprocessed();
    }

    @Test
    void ignoresUnrelatedSignedEvents() throws Exception {
        assertThat(deliver(body.replace("payment_intent.succeeded", "payment_intent.created"))).isEqualTo(204);
        assertPendingAndUnprocessed();
    }

    @Test
    void secondEventForSamePaymentDoesNotRewriteOrder() throws Exception {
        assertThat(deliver(body)).isEqualTo(204);
        String version = "SELECT xmin::text FROM checkout_order WHERE id = ?";
        var confirmed = jdbc.queryForObject(version, String.class, order);
        assertThat(deliver(body.replace("evt_", "evt_retry_"))).isEqualTo(204);
        assertThat(status(order)).isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM order_outbox WHERE message_key = ? AND topic = 'orders'
                    AND body->>'type' = 'order.confirmed' AND body->'payload'->>'quantity' = '2'
                """, Integer.class, order.toString())).isOne();
        assertThat(jdbc.queryForObject(version, String.class, order)).isEqualTo(confirmed);
    }

    private int deliver(String payload) throws Exception {
        return MockMvcBuilders.standaloneSetup(webhook).build().perform(post("/webhooks/stripe")
                .header("Stripe-Signature", sign(payload, Instant.now().getEpochSecond()))
                .contentType("application/json").content(payload)).andReturn().getResponse().getStatus();
    }

    private void assertPendingAndUnprocessed() {
        assertThat(status(order)).isEqualTo("PENDING_PAYMENT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM processed_stripe_event WHERE event_id = ?",
                Integer.class, "evt_" + order)).isZero();
    }

    @Test
    void onlyOneConfirmationAcrossConcurrentRetries() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(webhook).build();
        long now = Instant.now().getEpochSecond();
        var signature = sign(body, now);
        assertThat(mvc.perform(post("/webhooks/stripe").header("Stripe-Signature", signature)
                .content(body + " ")).andReturn().getResponse().getStatus()).isEqualTo(400);
        assertThat(mvc.perform(post("/webhooks/stripe").header("Stripe-Signature", sign(body, now - 400))
                .content(body)).andReturn().getResponse().getStatus()).isEqualTo(400);
        var wrong = body.replace(":2500,", ":2400,");
        assertThat(mvc.perform(post("/webhooks/stripe").header("Stripe-Signature", sign(wrong, now))
                .content(wrong)).andReturn().getResponse().getStatus()).isEqualTo(409);
        assertThat(status(order)).isEqualTo("PENDING_PAYMENT");
        try (var pool = Executors.newFixedThreadPool(3)) {
            java.util.concurrent.Callable<Integer> deliver = () -> mvc.perform(post("/webhooks/stripe")
                    .header("Stripe-Signature", signature).content(body)).andReturn().getResponse().getStatus();
            for (var result : pool.invokeAll(java.util.List.of(deliver, deliver, deliver))) {
                assertThat(result.get()).isEqualTo(204);
            }
        }
        assertThat(status(order)).isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM order_outbox WHERE message_key = ? AND topic = 'orders'
                    AND body->>'type' = 'order.confirmed' AND body->'payload'->>'quantity' = '2'
                """, Integer.class, order.toString())).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM processed_stripe_event WHERE event_id = ?",
                Integer.class, "evt_" + order)).isOne();
    }

    private String status(UUID order) {
        return jdbc.queryForObject("SELECT status FROM checkout_order WHERE id = ?", String.class, order);
    }

    private String sign(String body, long timestamp) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("whsec_fixture".getBytes(UTF_8), "HmacSHA256"));
        return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(
                mac.doFinal((timestamp + "." + body).getBytes(UTF_8)));
    }
}
