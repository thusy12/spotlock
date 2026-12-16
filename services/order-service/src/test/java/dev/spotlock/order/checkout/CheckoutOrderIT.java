package dev.spotlock.order.checkout;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import dev.spotlock.order.messaging.OrderPublisher;
import org.springframework.kafka.core.KafkaTemplate;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import dev.spotlock.order.payment.PaymentGateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

@SpringBootTest(properties = {"spotlock.outbox.initial-delay=PT1H", "spring.kafka.admin.auto-create=false",
        "spring.kafka.listener.auto-startup=false", "spotlock.tickets.signing-key=test-only-ticket-signing-key-32-bytes"})
@Testcontainers
class CheckoutOrderIT {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private CheckoutController checkout;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private BookingHoldClient booking;
    @MockitoBean private PaymentGateway payments;
    @MockitoBean private KafkaTemplate<String, String> kafka;
    @Autowired private OrderPublisher publisher;

    @Test
    void storesAuthoritativePricesAndCreatesOnlyOneOrderForTheHold() {
        var holdId = UUID.randomUUID();
        var tenantId = UUID.randomUUID();
        var request = new CheckoutController.Request(holdId,
                new CheckoutController.Customer("Ada", "ada@example.com", null),
                List.of(new CheckoutController.TierRequest("Standard", 2)));
        when(booking.find(holdId)).thenReturn(new BookingHoldClient.Hold(tenantId, UUID.randomUUID(), 2,
                Instant.now().plusSeconds(120), List.of(new BookingHoldClient.PriceTier("Standard",
                new BookingHoldClient.Price(new BigDecimal("12.50"), "LKR")))));

        when(payments.createIntent(any(UUID.class), eq(new BigDecimal("25.00")), eq("LKR")))
                .thenThrow(new PaymentGateway.Unavailable())
                .thenReturn(new PaymentGateway.Intent("pi_test", "pi_test_secret"));
        assertThatThrownBy(() -> checkout.create(request)).hasMessageContaining("503");
        UUID originalId = jdbc.queryForObject("SELECT id FROM checkout_order WHERE hold_id = ?", UUID.class, holdId);
        var order = checkout.create(request).getBody();
        assertThat(order).isNotNull();
        assertThat(order.id()).isEqualTo(originalId);
        assertThat(order.clientSecret()).isEqualTo("pi_test_secret");
        assertThat(order.status().name()).isEqualTo("PENDING_PAYMENT");
        assertThat(order.total()).isEqualByComparingTo("25.00");
        assertThat(jdbc.queryForMap("""
                SELECT tenant_id, status, payment_intent_id, tier_snapshot -> 0 ->> 'unitPrice' AS unit_price
                FROM checkout_order WHERE hold_id = ?
                """, holdId)).containsEntry("tenant_id", tenantId)
                .containsEntry("status", "PENDING_PAYMENT")
                .containsEntry("payment_intent_id", "pi_test")
                .containsEntry("unit_price", "12.50");
        var differentCustomer = new CheckoutController.Request(holdId,
                new CheckoutController.Customer("Grace", "grace@example.com", null), request.tiers());
        assertThatThrownBy(() -> checkout.create(differentCustomer))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("409");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM checkout_order WHERE hold_id = ?",
                Long.class, holdId)).isEqualTo(1L);
    }

    @Test
    void confirmsFreeOrderWithoutCallingStripe() {
        var holdId = UUID.randomUUID();
        when(booking.find(holdId)).thenReturn(new BookingHoldClient.Hold(UUID.randomUUID(), UUID.randomUUID(), 1,
                Instant.now().plusSeconds(120), List.of(new BookingHoldClient.PriceTier("Free",
                new BookingHoldClient.Price(new BigDecimal("0.00"), "LKR")))));
        var request = new CheckoutController.Request(holdId,
                new CheckoutController.Customer("Ada", "ada@example.com", null),
                List.of(new CheckoutController.TierRequest("Free", 1)));

        var order = checkout.create(request).getBody();
        assertThat(order).isNotNull();
        assertThat(order.clientSecret()).isNull();
        assertThat(jdbc.queryForObject("SELECT status FROM checkout_order WHERE id = ?", String.class, order.id()))
                .isEqualTo("CONFIRMED");
        assertThat(checkout.create(request).getBody().id()).isEqualTo(order.id());
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM order_outbox WHERE message_key = ?
                    AND body->'payload'->>'holdId' = ? AND body->>'type' = 'order.confirmed'
                """, Integer.class, order.id().toString(), holdId.toString())).isOne();
        verifyNoInteractions(payments);

        when(kafka.send(eq("orders"), eq(order.id().toString()), any(String.class)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker offline")))
                .thenReturn(CompletableFuture.completedFuture(null));
        assertThatThrownBy(publisher::publishPending).isInstanceOf(IllegalStateException.class);
        assertThat(published(order.id())).isFalse();
        publisher.publishPending();
        assertThat(published(order.id())).isTrue();
        publisher.publishPending();
        org.mockito.Mockito.verify(kafka, org.mockito.Mockito.times(2))
                .send(eq("orders"), eq(order.id().toString()), any(String.class));
    }

    private boolean published(UUID order) {
        return jdbc.queryForObject("SELECT published_at IS NOT NULL FROM order_outbox WHERE message_key = ?",
                Boolean.class, order.toString());
    }
}
