package dev.spotlock.order.checkout;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.math.BigDecimal;

import dev.spotlock.order.ticket.TicketSigner;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.security.oauth2.jwt.JwtDecoder;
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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@Testcontainers
@SpringBootTest(properties = {"spotlock.outbox.enabled=false", "spring.kafka.admin.auto-create=false",
        "spring.kafka.listener.auto-startup=false", "spotlock.tickets.signing-key=test-only-ticket-signing-key-32-bytes"})
class WalkInIT {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired OrderStore orders;
    @MockitoBean BookingHoldClient lookup;
    @Autowired JdbcTemplate jdbc;
    @Autowired TicketSigner signer;
    @Autowired WebApplicationContext context;
    @MockitoBean JwtDecoder decoder;

    private final UUID tenant = UUID.randomUUID();
    private final UUID slot = UUID.randomUUID();
    private Jwt user(UUID business, String role) {
        return Jwt.withTokenValue("demo").header("alg", "RS256").subject("door-staff")
                .claim("azp", "spotlock-web").claim("tenant_id", business.toString())
                .claim("realm_access", Map.of("roles", List.of(role))).build();
    }

    @Test
    void staffSaleThenSignedAttendanceAndOfflineCancellation() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class)).build();
        var hold = UUID.randomUUID();
        var key = UUID.randomUUID();
        var start = Instant.now().plus(java.time.Duration.ofDays(3));
        var price = new BookingHoldClient.Price(BigDecimal.TEN, "USD");
        when(lookup.find(hold)).thenReturn(new BookingHoldClient.Hold(tenant, slot, 1, 4, Instant.now().plusSeconds(400),
                List.of(new BookingHoldClient.PriceTier("Adult", price)), start, start.plusSeconds(3600)));
        String booking = """
                {"holdId":"%s","customer":{"name":"Sam","email":"sam@example.com"},
                 "tiers":[{"name":"Adult","quantity":1}]}
                """.formatted(hold);
        String body = """
                {"booking":%s,"method":"CARD_PRESENT","expectedTotal":10,"currency":"USD"}
                """.formatted(booking);
        var request = post("/orders/walk-in").header("Authorization", "Bearer demo")
                .header("Idempotency-Key", key).contentType("application/json");
        when(decoder.decode("demo")).thenReturn(user(UUID.randomUUID(), "STAFF"));
        mvc.perform(request.content(body)).andExpect(status().isNotFound());
        when(decoder.decode("demo")).thenReturn(user(tenant, "STAFF"));
        mvc.perform(request.content(body.replace("10,", "12,"))).andExpect(status().isConflict());
        mvc.perform(request.content(body)).andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("CONFIRMED"));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM order_outbox WHERE tenant_id = ? AND body->>'type' = 'order.confirmed'
                  AND body->'payload'->>'startsAt' IS NOT NULL AND body->'payload'->>'endsAt' IS NOT NULL
                """, Integer.class, tenant)).isOne();
        jdbc.update("UPDATE checkout_order SET hold_expires_at = now() WHERE tenant_id = ?", tenant);
        mvc.perform(request.content(body)).andExpect(status().isOk());
        org.mockito.Mockito.verify(lookup, org.mockito.Mockito.times(3)).find(hold);
        mvc.perform(request.content(body.replace("CARD_PRESENT", "CASH"))).andExpect(status().isConflict());
        mvc.perform(post("/public/orders").contentType("application/json").content(booking)).andExpect(status().isNotFound());
        var order = jdbc.queryForObject("""
                SELECT id FROM checkout_order WHERE tenant_id = ? AND offline_method = 'CARD_PRESENT'
                    AND recorded_by = 'door-staff' AND payment_intent_id IS NULL
                """, UUID.class, tenant);
        jdbc.update("""
                INSERT INTO ticket (id, tenant_id, order_id, slot_id, position, qr_payload)
                VALUES (?, ?, ?, ?, 1, 'test')
                """, UUID.randomUUID(), tenant, order, slot);
        orders.markDelivered(tenant, order);
        var reminder = post("/orders/" + order + "/remind").header("Authorization", "Bearer demo")
                .header("Idempotency-Key", UUID.randomUUID());
        mvc.perform(reminder).andExpect(status().isAccepted());
        mvc.perform(reminder).andExpect(status().isAccepted());
        assertThat(orders.pendingNotice(tenant, order, OrderStore.NoticeKind.REMINDER)).isPresent();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM order_outbox WHERE tenant_id = ? AND body->>'type' = 'order.reminder'
                """, Integer.class, tenant)).isOne();
        orders.markNoticeDelivered(tenant, order, OrderStore.NoticeKind.REMINDER);
        assertThat(orders.pendingNotice(tenant, order, OrderStore.NoticeKind.REMINDER)).isEmpty();
        var token = signer.guestToken(tenant, order, Instant.now().plusSeconds(600));
        var url = "/public/orders/" + order;
        mvc.perform(post(url + "/attendance").header("X-Order-Token", "bad")
                .header("Idempotency-Key", UUID.randomUUID())).andExpect(status().isNotFound());
        var attend = post(url + "/attendance").header("X-Order-Token", token).header("Idempotency-Key", UUID.randomUUID());
        mvc.perform(attend).andExpect(status().isNoContent());
        mvc.perform(attend).andExpect(status().isNoContent());
        assertThat(orders.pendingNotice(tenant, order, OrderStore.NoticeKind.REMINDER)).isEmpty();
        assertThat(orders.receipt(tenant, order).orElseThrow().attending()).isTrue();
        mvc.perform(post(url + "/cancel").header("X-Order-Token", token).header("Idempotency-Key", UUID.randomUUID())
                .contentType("application/json").content("""
                    {"expectedRefund":10}
                    """)).andExpect(status().isOk());
        mvc.perform(attend).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refund_request WHERE tenant_id = ?", Integer.class, tenant)).isZero();
        assertThat(orders.bookings(tenant, Instant.now(), start.plusSeconds(1), "ALL").getFirst().cancellationRefund())
                .isEqualByComparingTo("10");
    }
}
