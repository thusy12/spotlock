package dev.spotlock.order.checkout;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

import dev.spotlock.order.payment.PaymentGateway;
import dev.spotlock.order.payment.RefundWorker;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static dev.spotlock.order.checkout.CancellationStore.RefundChoice.FULL;
import static dev.spotlock.order.checkout.CancellationStore.RefundChoice.POLICY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Testcontainers
@SpringBootTest(properties = {"spotlock.outbox.enabled=false", "spring.kafka.admin.auto-create=false",
        "spring.kafka.listener.auto-startup=false", "spotlock.tickets.signing-key=test-only-ticket-signing-key-32-bytes"})
class StaffCancellationIT {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired CancellationController controller;
    @Autowired JdbcTemplate jdbc;
    @Autowired RefundWorker worker;
    @Autowired OrderStore store;
    @Autowired dev.spotlock.order.ticket.TicketSigner signer;
    @MockitoBean PaymentGateway stripe;

    @Test
    void onlyManagersCanOverridePolicyAndConcurrentRequestsAuditAndRefundOnce() throws Exception {
        var tenant = UUID.randomUUID();
        var order = UUID.randomUUID();
        var slot = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO checkout_order (tenant_id, id, slot_id, hold_id, hold_expires_at, status, customer_name,
                    customer_email, currency, subtotal, fees, total, tier_snapshot, payment_intent_id, starts_at, ends_at)
                VALUES (?, ?, ?, ?, now(), 'CONFIRMED', 'Test', 'test@example.com', 'LKR', 10, 0, 10,
                    '[{"quantity":1}]', 'pi_staff', now() + interval '36 hours', now() + interval '37 hours')
                """, tenant, order, slot, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO ticket (id, tenant_id, order_id, slot_id, position, qr_payload)
                VALUES (?, ?, ?, ?, 1, ?)
                """, UUID.randomUUID(), tenant, order, slot, order.toString());

        var manager = token(tenant, "MANAGER");
        var full = new CancellationController.Confirmation(BigDecimal.TEN);
        assertThatThrownBy(() -> controller.staffCancel(token(tenant, "STAFF"), order, FULL, "a", full))
                .hasMessageContaining("403");
        assertThatThrownBy(() -> controller.staffPreview(token(UUID.randomUUID(), "OWNER"), order, FULL))
                .hasMessageContaining("404");
        assertThatThrownBy(() -> controller.staffCancel(manager, order, FULL, "", full)).hasMessageContaining("400");
        assertThat(controller.staffPreview(manager, order, POLICY).getBody().refund()).isEqualByComparingTo("5");
        assertThatThrownBy(() -> controller.staffCancel(manager, order, POLICY, "b", full)).hasMessageContaining("409");
        assertThat(controller.staffPreview(token(tenant, "OWNER"), order, FULL).getBody().refund())
                .isEqualByComparingTo("10");

        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> controller.staffCancel(manager, order, FULL, "c", full).getBody());
            var second = pool.submit(() -> controller.staffCancel(manager, order, FULL, "d", full).getBody());
            assertThat(first.get().cancelled()).isTrue();
            assertThat(second.get()).isEqualTo(first.get());
        }
        assertThat(jdbc.queryForObject("""
                SELECT actor FROM staff_cancellation_audit WHERE tenant_id = ? AND order_id = ?
                    AND refund_choice = 'FULL' AND refund = 10 AND currency = 'LKR'
                """, String.class, tenant, order)).isEqualTo("manager-123");
        assertThat(jdbc.queryForObject("SELECT status FROM ticket WHERE tenant_id = ? AND order_id = ?",
                String.class, tenant, order)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM order_outbox WHERE tenant_id = ? AND message_key = ? AND body->>'type' = 'order.cancelled'
                """, Integer.class, tenant, order.toString())).isOne();
        var cancelled = OrderStore.NoticeKind.CANCELLATION;
        var refunded = OrderStore.NoticeKind.REFUND;
        assertThat(store.pendingNotice(UUID.randomUUID(), order, cancelled)).isEmpty();
        String secret = UUID.randomUUID().toString();
        var notifications = new ConfirmationController(store, signer, secret);
        assertThatThrownBy(() -> notifications.notice(tenant, order, cancelled, "wrong")).hasMessageContaining("403");
        assertThat(notifications.notice(tenant, order, cancelled, secret).getBody().email()).isEqualTo("test@example.com");
        assertThat(store.pendingNotice(tenant, order, refunded)).isEmpty();
        notifications.noticeDelivered(tenant, order, cancelled, secret);
        assertThat(store.pendingNotice(tenant, order, cancelled)).isEmpty();
        when(stripe.refund(order, "pi_staff", 1000L, "LKR", null)).thenReturn(new PaymentGateway.Refund("re_staff", true));
        worker.processOne();
        worker.processOne();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM order_outbox WHERE tenant_id = ? AND message_key = ? AND body->>'type' = 'order.refunded'
                """, Integer.class, tenant, order.toString())).isOne();
        assertThat(store.pendingNotice(tenant, order, refunded).orElseThrow().amount()).isEqualByComparingTo("10");
        store.markNoticeDelivered(tenant, order, refunded);
        assertThat(store.pendingNotice(tenant, order, refunded)).isEmpty();
        verify(stripe).refund(order, "pi_staff", 1000L, "LKR", null);
        assertThat(controller.staffPreview(manager, order, POLICY).getBody().refunded()).isTrue();
    }

    private static Jwt token(UUID tenant, String role) {
        return Jwt.withTokenValue("test").header("alg", "RS256").subject("manager-123")
                .claim("azp", "spotlock-web").claim("tenant_id", tenant.toString())
                .claim("realm_access", Map.of("roles", List.of(role))).build();
    }
}
