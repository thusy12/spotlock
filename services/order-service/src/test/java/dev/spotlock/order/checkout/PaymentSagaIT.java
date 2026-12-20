package dev.spotlock.order.checkout;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import dev.spotlock.order.payment.PaymentConfirmation;
import dev.spotlock.order.payment.PaymentGateway;
import dev.spotlock.order.ticket.TicketSigner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@Testcontainers
@DirtiesContext
@SpringBootTest(properties = "spotlock.tickets.signing-key=test-only-ticket-signing-key-32-bytes")
class PaymentSagaIT {
    @Container static final PostgreSQLContainer ORDERS = new PostgreSQLContainer("postgres:17");
    @Container static final PostgreSQLContainer BOOKING = new PostgreSQLContainer("postgres:17");
    @Container static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.2").withStartupAttempts(2);

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", ORDERS::getJdbcUrl);
        properties.add("spring.datasource.username", ORDERS::getUsername);
        properties.add("spring.datasource.password", ORDERS::getPassword);
        properties.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired CheckoutController checkout;
    @Autowired CancellationController cancellations;
    @Autowired PaymentConfirmation payments;
    @Autowired TicketSigner signer;
    @Autowired JdbcTemplate orders;
    @MockitoBean BookingHoldClient lookup;
    @MockitoBean PaymentGateway stripe;

    @Test
    void repeatedCaptureConvertsCapacityAndIssuesSignedTicketsThroughKafka(@TempDir Path temp) throws Exception {
        var jar = Path.of(System.getProperty("booking.jar"));
        assertThat(jar).as("Run Maven verify from the Spotlock root to package booking first").isRegularFile();
        var booking = new JdbcTemplate(new DriverManagerDataSource(
                BOOKING.getJdbcUrl(), BOOKING.getUsername(), BOOKING.getPassword()));
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", jar.toString(), "--server.port=0", "--server.address=127.0.0.1",
                "--spring.datasource.url=" + BOOKING.getJdbcUrl(),
                "--spring.datasource.username=" + BOOKING.getUsername(),
                "--spring.kafka.bootstrap-servers=" + KAFKA.getBootstrapServers());
        builder.environment().put("SPRING_DATASOURCE_PASSWORD", BOOKING.getPassword());
        var process = builder.directory(temp.toFile()).redirectErrorStream(true).start();
        // Drain the child JVM without leaving a locked log file in JUnit's temp directory on Windows.
        var log = new StringBuffer();
        var reader = Thread.startVirtualThread(() -> {
            try (var output = process.inputReader()) {
                String line;
                while ((line = output.readLine()) != null) {
                    log.append(line).append(System.lineSeparator());
                }
            } catch (IOException error) {
                log.append(error);
            }
        });
        try {
            await().atMost(Duration.ofSeconds(90)).until(() -> {
                if (!process.isAlive()) {
                    throw new IllegalStateException(log.toString());
                }
                return log.indexOf("Started BookingApplication") >= 0;
            });
            var tenant = UUID.randomUUID();
            var slot = UUID.randomUUID();
            var hold = UUID.randomUUID();
            seedHold(booking, tenant, slot, hold);
            // Only the authenticated hold lookup and Stripe transport are stubbed.
            when(lookup.find(hold)).thenReturn(new BookingHoldClient.Hold(tenant, slot, 2, 2,
                    Instant.now().plusSeconds(300), List.of(new BookingHoldClient.PriceTier("Adult",
                    new BookingHoldClient.Price(new BigDecimal("12.50"), "LKR"))),
                    Instant.now().plus(Duration.ofHours(36)), Instant.now().plus(Duration.ofHours(37)),
                    """
                    {"freeUntilHoursBefore":72,"partialRefundPercent":25,"partialUntilHoursBefore":24,"noRefundAfter":true}
                    """));
            when(stripe.createIntent(any(), any(), eq("LKR")))
                    .thenReturn(new PaymentGateway.Intent("pi_saga", "secret"));
            var request = new CheckoutController.Request(hold,
                    new CheckoutController.Customer("Ada", "ada@example.com", null),
                    List.of(new CheckoutController.TierRequest("Adult", 2)));
            var created = checkout.create(request);
            var order = created.getBody().id();
            var token = created.getHeaders().getFirst("X-Order-Token");
            assertThat(checkout.receipt(order, token).getBody().tickets()).isEmpty();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> checkout.receipt(order, token + "x"))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                    .hasMessageContaining("404");
            payments.process("evt_saga", order, "pi_saga", "lkr", 2500, false);
            payments.process("evt_saga", order, "pi_saga", "lkr", 2500, false);

            await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
                assertThat(booking.queryForMap("SELECT held, sold FROM slot WHERE id = ?", slot))
                        .containsEntry("held", 0).containsEntry("sold", 2);
                assertThat(booking.queryForObject("SELECT status FROM booking_hold WHERE id = ?", String.class, hold))
                        .isEqualTo("CONVERTED");
                assertThat(orders.query("SELECT id, qr_payload FROM ticket WHERE order_id = ?",
                        (row, index) -> signer.verify(row.getString(2), tenant, order, slot,
                                row.getObject(1, UUID.class)), order)).containsExactly(true, true);
            });
            var receipt = checkout.receipt(order, token);
            assertThat(receipt.getHeaders().getFirst("X-Order-Token")).isEqualTo(token);
            assertThat(receipt.getHeaders().getCacheControl()).contains("no-store");
            assertThat(receipt.getBody().tickets()).extracting(OrderStore.IssuedTicket::position)
                    .containsExactly(1, 2);
            assertThat(orders.queryForObject("SELECT count(*) FROM order_outbox WHERE message_key = ?",
                    Integer.class, order.toString())).isOne();
            var port = java.util.regex.Pattern.compile("Tomcat started on port ([0-9]+)").matcher(log.toString());
            assertThat(port.find()).as("Booking HTTP port").isTrue();
            var client = org.springframework.web.client.RestClient.create("http://127.0.0.1:" + port.group(1));
            client.post().uri("/public/saga-test/waitlist").header("Idempotency-Key", "join-next")
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .body(java.util.Map.of("email", "next@example.org", "quantity", 2, "slotId", slot))
                    .retrieve().toBodilessEntity();
            cancelAndVerifyRefund(booking, slot, order, token);
            verifyRefill(booking, client, tenant, slot);
        } finally {
            process.destroy();
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor();
            }
            reader.join();
        }
    }

    private record Accepted(UUID holdId, UUID slotId, int quantity, Instant expiresAt) {}

    private void verifyRefill(JdbcTemplate booking, org.springframework.web.client.RestClient client, UUID tenant, UUID slot) {
        var offer = booking.queryForMap("""
                SELECT body->'payload'->>'offerId' AS id, body->'payload'->>'token' AS token FROM booking_outbox
                WHERE tenant_id = ? AND body->>'type' = 'waitlist.offer-created'
                  AND body->'payload'->>'email' = 'next@example.org'
                """, tenant);
        var accepted = client.post().uri("/public/waitlist-offers/{id}/accept?tenantSlug=saga-test", offer.get("id"))
                .header("Idempotency-Key", "accept-next").header("X-Offer-Token", offer.get("token").toString())
                .retrieve().body(Accepted.class);
        assertThat(accepted.slotId()).isEqualTo(slot);
        assertThat(accepted.quantity()).isEqualTo(2);
        when(lookup.find(accepted.holdId())).thenReturn(new BookingHoldClient.Hold(tenant, slot, 2, 2,
                accepted.expiresAt(), List.of(new BookingHoldClient.PriceTier("Adult",
                new BookingHoldClient.Price(new BigDecimal("12.50"), "LKR"))),
                Instant.now().plus(Duration.ofHours(36)), Instant.now().plus(Duration.ofHours(37))));
        when(stripe.createIntent(any(), any(), eq("LKR"))).thenReturn(new PaymentGateway.Intent("pi_next", "secret"));
        var replacement = checkout.create(new CheckoutController.Request(accepted.holdId(),
                new CheckoutController.Customer("Next", "next@example.org", null),
                List.of(new CheckoutController.TierRequest("Adult", 2))));
        var id = replacement.getBody().id();
        payments.process("evt_next", id, "pi_next", "lkr", 2500, false);
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertThat(booking.queryForMap("SELECT held, sold FROM slot WHERE id = ?", slot))
                    .containsEntry("held", 0).containsEntry("sold", 2);
            assertThat(checkout.receipt(id, replacement.getHeaders().getFirst("X-Order-Token"))
                    .getBody().tickets()).hasSize(2);
        });
    }

    private void cancelAndVerifyRefund(JdbcTemplate booking, UUID slot, UUID order, String token) {
        var preview = cancellations.preview(order, token).getBody();
        assertThat(preview.refund()).isEqualByComparingTo("6.25");
        assertThat(preview.currency()).isEqualTo("LKR");
        var confirmation = new CancellationController.Confirmation(preview.refund());
        when(stripe.refund(order, "pi_saga", 625L, "LKR", null))
                .thenReturn(new PaymentGateway.Refund("re_saga", true));
        assertThat(cancellations.cancel(order, token, "first", confirmation).getBody().cancelled()).isTrue();
        assertThat(cancellations.cancel(order, token, "retry", confirmation).getBody().refund())
                .isEqualByComparingTo("6.25");
        assertThat(checkout.receipt(order, token).getBody().tickets()).isEmpty();
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(booking.queryForObject("SELECT sold FROM slot WHERE id = ?", Integer.class, slot)).isZero();
            assertThat(cancellations.preview(order, token).getBody().refunded()).isTrue();
        });
        org.mockito.Mockito.verify(stripe).refund(order, "pi_saga", 625L, "LKR", null);
        assertThat(orders.queryForObject("SELECT count(*) FROM order_outbox WHERE message_key = ?",
                Integer.class, order.toString())).isEqualTo(3);
    }

    private static void seedHold(JdbcTemplate db, UUID tenant, UUID slot, UUID hold) {
        var venue = UUID.randomUUID();
        var offering = UUID.randomUUID();
        db.update("""
                INSERT INTO tenant (id, slug, name, country, currency, time_zone)
                VALUES (?, 'saga-test', 'Demo', 'LK', 'LKR', 'Asia/Colombo')
                """, tenant);
        db.update("""
                INSERT INTO venue (tenant_id, id, name, address, time_zone)
                VALUES (?, ?, 'Studio', '1 Main Street', 'Asia/Colombo')
                """, tenant, venue);
        db.update("""
                INSERT INTO offering (tenant_id, id, venue_id, type, name, duration_minutes,
                    capacity, max_per_order, status, price_tiers)
                VALUES (?, ?, ?, 'CLASS', 'Pottery', 60, 2, 2, 'PUBLISHED',
                    '[{"name":"Adult","price":{"amount":12.50,"currency":"LKR"}}]'::jsonb)
                """, tenant, offering, venue);
        db.update("""
                INSERT INTO slot (tenant_id, id, offering_id, starts_at, ends_at, capacity, held, status)
                VALUES (?, ?, ?, now() + interval '36 hours', now() + interval '37 hours', 2, 2, 'OPEN')
                """, tenant, slot, offering);
        db.update("""
                INSERT INTO booking_hold (tenant_id, id, slot_id, quantity, idempotency_key, expires_at)
                VALUES (?, ?, ?, 2, 'saga', now() + interval '5 minutes')
                """, tenant, hold, slot);
    }
}
