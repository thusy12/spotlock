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
import org.springframework.test.annotation.DirtiesContext;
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

@Testcontainers
@DirtiesContext
@SpringBootTest(properties = {"spotlock.outbox.initial-delay=PT1H", "spring.kafka.admin.auto-create=false",
        "spring.kafka.listener.auto-startup=false", "spotlock.tickets.signing-key=test-only-ticket-signing-key-32-bytes"})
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
    @Autowired private OrderStore orders;
    @Autowired private CancellationController cancellations;
    @Autowired private dev.spotlock.order.ticket.TicketSigner signer;

    @Test
    void confirmationRequiresServiceKeyAndMatchingTenantAndStopsAfterDelivery() {
        var tenant = UUID.randomUUID();
        var hold = UUID.randomUUID();
        var start = Instant.now().plusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var tier = new BookingHoldClient.PriceTier("Guest", new BookingHoldClient.Price(BigDecimal.ZERO, "LKR"));
        when(booking.find(hold)).thenReturn(new BookingHoldClient.Hold(tenant, UUID.randomUUID(), 1, 1,
                Instant.now().plusSeconds(120), List.of(tier), start, start.plusSeconds(1800)));
        var order = checkout.create(new CheckoutController.Request(hold,
                new CheckoutController.Customer("Guest", "guest@example.com", null),
                List.of(new CheckoutController.TierRequest("Guest", 1)))).getBody().id();
        String key = UUID.randomUUID().toString();
        var controller = new ConfirmationController(orders, signer, key);
        assertThatThrownBy(() -> controller.delivery(tenant, order, "")).hasMessageContaining("403");
        assertThatThrownBy(() -> controller.delivered(tenant, order, "invalid")).hasMessageContaining("403");
        assertThat(controller.delivery(UUID.randomUUID(), order, key).getBody()).isNull();
        var details = controller.delivery(tenant, order, key).getBody();
        assertThat(details.startsAt()).isEqualTo(start);
        assertThat(details.endsAt()).isEqualTo(start.plusSeconds(1800));
        assertThat(signer.guestTenant(details.token(), order, Instant.now())).contains(tenant);
        controller.delivered(tenant, order, key);
        assertThat(controller.delivery(tenant, order, key).getBody()).isNull();
        var end = start.plusSeconds(3600);
        assertThat(orders.bookings(tenant, start, end, "CONFIRMED")).singleElement()
                .satisfies(row -> {
                    assertThat(row.quantity()).isOne();
                    assertThat(row.resendable()).isTrue();
                });
        assertThat(orders.bookings(tenant, start, end, "FAILED")).isEmpty();
        assertThat(orders.bookings(UUID.randomUUID(), start, end, "ALL")).isEmpty();
        assertThat(orders.requestResend(UUID.randomUUID(), order)).isFalse();
        assertThat(orders.requestResend(tenant, order)).isTrue();
        assertThat(orders.requestResend(tenant, order)).isFalse();
        assertThat(orders.delivery(tenant, order)).isPresent();
    }
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private BookingHoldClient booking;
    @MockitoBean private PaymentGateway payments;
    @MockitoBean private KafkaTemplate<String, String> kafka;
    @Autowired private OrderPublisher publisher;

    @Test
    void signedLinkCancelsOnceAndRejectsInvalidAccessOrChangedQuote() throws Exception {
        var tenant = UUID.randomUUID();
        var hold = UUID.randomUUID();
        var slot = UUID.randomUUID();
        var start = Instant.now().plusSeconds(3600);
        var tier = new BookingHoldClient.PriceTier("Guest", new BookingHoldClient.Price(BigDecimal.ZERO, "LKR"));
        when(booking.find(hold)).thenReturn(new BookingHoldClient.Hold(tenant, slot, 1, 1,
                Instant.now().plusSeconds(120), List.of(tier), start, start.plusSeconds(1800)));
        var order = checkout.create(new CheckoutController.Request(hold,
                new CheckoutController.Customer("Guest", "guest@example.com", null),
                List.of(new CheckoutController.TierRequest("Guest", 1)))).getBody().id();
        var serviceKey = UUID.randomUUID().toString();
        var token = new ConfirmationController(orders, signer, serviceKey)
                .delivery(tenant, order, serviceKey).getBody().token();
        var confirmation = new CancellationController.Confirmation(BigDecimal.ZERO);
        assertThatThrownBy(() -> cancellations.preview(order, token)).hasMessageContaining("409");
        jdbc.update("""
                INSERT INTO ticket (id, tenant_id, order_id, slot_id, position, qr_payload)
                VALUES (?, ?, ?, ?, 1, ?)
                """, UUID.randomUUID(), tenant, order, slot, order.toString());
        for (String invalid : List.of(token + "x", signer.guestToken(tenant, order, Instant.EPOCH),
                signer.guestToken(tenant, UUID.randomUUID(), start), signer.guestToken(UUID.randomUUID(), order, start))) {
            assertThatThrownBy(() -> cancellations.cancel(order, invalid, "a", confirmation)).hasMessageContaining("404");
        }
        assertThatThrownBy(() -> cancellations.cancel(order, token, "b",
                new CancellationController.Confirmation(BigDecimal.ONE))).hasMessageContaining("409");
        assertThatThrownBy(() -> cancellations.cancel(order, token, "", confirmation)).hasMessageContaining("400");
        jdbc.update("UPDATE checkout_order SET cancellation_policy = 'invalid' WHERE id = ?", order);
        assertThatThrownBy(() -> cancellations.preview(order, token)).hasMessageContaining("409");
        jdbc.update("UPDATE checkout_order SET cancellation_policy = NULL WHERE id = ?", order);
        assertThat(cancellations.preview(order, token).getBody().refund()).isZero();
        assertThat(checkout.receipt(order, token).getBody().tickets()).hasSize(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> cancellations.cancel(order, token, "same", confirmation).getBody());
            var second = executor.submit(() -> cancellations.cancel(order, token, "same", confirmation).getBody());
            assertThat(first.get().cancelled()).isTrue();
            assertThat(second.get()).isEqualTo(first.get());
        }
        assertThat(checkout.receipt(order, token).getBody().status()).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT status FROM ticket WHERE order_id = ?", String.class, order))
                .isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refund_request WHERE order_id = ?", Integer.class, order))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM order_outbox WHERE message_key = ?", Integer.class,
                order.toString())).isEqualTo(2);
        verifyNoInteractions(payments);
    }

    @Test
    void storesAuthoritativePricesAndCreatesOnlyOneOrderForTheHold() {
        var holdId = UUID.randomUUID();
        var tenantId = UUID.randomUUID();
        var request = new CheckoutController.Request(holdId,
                new CheckoutController.Customer("Ada", "ada@example.com", null),
                List.of(new CheckoutController.TierRequest("Standard", 2)));
        when(booking.find(holdId)).thenReturn(new BookingHoldClient.Hold(tenantId, UUID.randomUUID(), 2, 2,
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

    @org.junit.jupiter.api.BeforeEach
    void clearOutbox() {
        jdbc.update("DELETE FROM order_outbox");
    }

    @Test
    void confirmsFreeOrderWithoutCallingStripe() {
        var holdId = UUID.randomUUID();
        when(booking.find(holdId)).thenReturn(new BookingHoldClient.Hold(UUID.randomUUID(), UUID.randomUUID(), 1, 1,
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

    @Test
    void concurrentCheckoutsCannotSplitTheLimitAcrossHolds() throws Exception {
        var tenant = UUID.randomUUID();
        var slot = UUID.randomUUID();
        var first = freeRequest(tenant, slot, "Ada@example.com");
        var second = freeRequest(tenant, slot, "ada@example.com");
        var start = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var results = pool.invokeAll(List.<java.util.concurrent.Callable<Integer>>of(
                    () -> attempt(start, first), () -> attempt(start, second)), 30, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(List.of(results.getFirst().get(), results.getLast().get())).containsExactlyInAnyOrder(201, 409);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM checkout_order WHERE slot_id = ?",
                Integer.class, slot)).isOne();
        assertThat(checkout.create(freeRequest(tenant, slot, "other@example.com")).getStatusCode().value()).isEqualTo(201);
        assertThat(checkout.create(freeRequest(tenant, UUID.randomUUID(), "ada@example.com"))
                .getStatusCode().value()).isEqualTo(201);
    }

    @Test
    void livePendingOrdersCountUntilTheirDeadline() {
        var tenant = UUID.randomUUID();
        var slot = UUID.randomUUID();
        var original = freeRequest(tenant, slot, "ada@example.com");
        var candidate = freeRequest(tenant, slot, "ada@example.com");
        var id = checkout.create(original).getBody().id();
        jdbc.update("UPDATE checkout_order SET status = 'PENDING_PAYMENT' WHERE id = ?", id);
        assertThatThrownBy(() -> checkout.create(candidate)).hasMessageContaining("409");
        jdbc.update("UPDATE checkout_order SET hold_expires_at = now() - interval '1 minute' WHERE id = ?", id);
        assertThat(checkout.create(candidate).getStatusCode().value()).isEqualTo(201);
    }

    private int attempt(java.util.concurrent.CyclicBarrier start, CheckoutController.Request request) throws Exception {
        start.await(10, java.util.concurrent.TimeUnit.SECONDS);
        try {
            return checkout.create(request).getStatusCode().value();
        } catch (org.springframework.web.server.ResponseStatusException failure) {
            return failure.getStatusCode().value();
        }
    }

    private CheckoutController.Request freeRequest(UUID tenant, UUID slot, String email) {
        var id = UUID.randomUUID();
        when(booking.find(id)).thenReturn(new BookingHoldClient.Hold(tenant, slot, 2, 3,
                Instant.now().plusSeconds(120), List.of(new BookingHoldClient.PriceTier("Free",
                new BookingHoldClient.Price(BigDecimal.ZERO, "LKR")))));
        return new CheckoutController.Request(id, new CheckoutController.Customer("Ada", email, null),
                List.of(new CheckoutController.TierRequest("Free", 2)));
    }

    private boolean published(UUID order) {
        return jdbc.queryForObject("SELECT published_at IS NOT NULL FROM order_outbox WHERE message_key = ?",
                Boolean.class, order.toString());
    }
}
