package dev.spotlock.order.checkout;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@Testcontainers
@SpringBootTest(properties = {"spotlock.outbox.enabled=false", "spring.kafka.admin.auto-create=false",
        "spring.kafka.listener.auto-startup=false", "spotlock.tickets.signing-key=test-only-ticket-signing-key-32-bytes"})
class CheckInIT {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired CheckInController controller;
    @Autowired JdbcTemplate jdbc;
    @Autowired TicketSigner signer;
    @Autowired WebApplicationContext context;
    @MockitoBean JwtDecoder decoder;

    private final UUID tenant = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private final UUID slot = UUID.randomUUID();
    private final UUID ticket = UUID.randomUUID();
    private final UUID device = UUID.randomUUID();
    private String payload;

    @org.junit.jupiter.api.BeforeEach
    void seed() {
        payload = signer.sign(tenant, order, slot, ticket);
        jdbc.update("""
                INSERT INTO checkout_order (tenant_id, id, slot_id, hold_id, hold_expires_at, status, customer_name,
                    customer_email, currency, subtotal, fees, total, tier_snapshot, starts_at, ends_at)
                VALUES (?, ?, ?, ?, now(), 'CONFIRMED', 'Sam', 'sam@example.com', 'LKR', 0, 0, 0,
                    '[{"quantity":1}]', now(), now() + interval '1 hour')
                """, tenant, order, slot, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO ticket (id, tenant_id, order_id, slot_id, position, qr_payload)
                VALUES (?, ?, ?, ?, 1, ?)
                """, ticket, tenant, order, slot, payload);
    }

    private Jwt user(UUID business, String role) {
        return Jwt.withTokenValue("demo").header("alg", "RS256").subject("door-staff")
                .claim("azp", "spotlock-web").claim("tenant_id", business.toString())
                .claim("realm_access", Map.of("roles", List.of(role))).build();
    }

    @Test
    void reportsCountIssuedTicketsOnceAndSeparateNoShowsFromFutureTickets() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class)).build();
        when(decoder.decode("owner")).thenReturn(user(tenant, "OWNER"));
        when(decoder.decode("staff")).thenReturn(user(tenant, "STAFF"));
        when(decoder.decode("other")).thenReturn(user(UUID.randomUUID(), "OWNER"));
        mvc.perform(get("/reports/sales").header("Authorization", "Bearer staff")).andExpect(status().isForbidden());
        jdbc.update("""
                UPDATE checkout_order SET subtotal=12.34, total=12.34, starts_at=now()-interval '2 hours',
                    ends_at=now()-interval '1 hour' WHERE tenant_id=? AND id=?
                """, tenant, order);
        var day = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        mvc.perform(get("/reports/sales").param("from", day.minusDays(1).toString()).param("to", day.plusDays(1).toString())
                .param("zone", "UTC").header("Authorization", "Bearer owner")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].net").value("12.34")).andExpect(jsonPath("$[0].missed").value(1));
        mvc.perform(get("/usage/orders").header("Authorization", "Bearer owner"))
                .andExpect(jsonPath("$[0].bookings").value(1)).andExpect(jsonPath("$[0].tickets").value(1));
        mvc.perform(get("/usage/orders").header("Authorization", "Bearer other"))
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void authenticatedManifestAndOnlineScan() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class)).build();
        when(decoder.decode("demo")).thenReturn(user(tenant, "STAFF"));
        mvc.perform(get("/check-ins/manifest").param("slotId", slot.toString())).andExpect(status().isUnauthorized());
        var response = mvc.perform(get("/check-ins/manifest").param("slotId", slot.toString())
                        .header("Authorization", "Bearer demo")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Sam")).andReturn().getResponse();
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        var digest = java.security.MessageDigest.getInstance("SHA-256").digest(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(response.getContentAsString()).contains(java.util.HexFormat.of().formatHex(digest))
                .doesNotContain(payload, "sam@example.com");
        mvc.perform(post("/check-ins").header("Authorization", "Bearer demo")
                .header("Idempotency-Key", UUID.randomUUID()).contentType("application/json").content("""
                    {"payload":"%s","slotId":"%s","door":"North","deviceId":"%s"}
                    """.formatted(payload, slot, device))).andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("VALID")).andExpect(jsonPath("$.door").value("North"));
    }

    @Test
    void invalidWrongEventAndCancelledTicketsNeverAdmit() {
        var staff = user(tenant, "STAFF");
        var other = user(UUID.randomUUID(), "MANAGER");
        var scan = new CheckInController.Scan(slot, "West", device, payload, null, null);
        assertThatThrownBy(() -> controller.scan(user(tenant, "GUEST"), UUID.randomUUID(), scan)).hasMessageContaining("403");
        assertThat(controller.manifest(other, slot).getBody()).isEmpty();
        assertThat(controller.scan(other, UUID.randomUUID(), scan).getBody().result()).isEqualTo("INVALID");
        assertThat(controller.scan(staff, UUID.randomUUID(), new CheckInController.Scan(
                UUID.randomUUID(), "West", device, payload, null, null)).getBody().result()).isEqualTo("WRONG_EVENT");
        assertThat(controller.scan(staff, UUID.randomUUID(), new CheckInController.Scan(
                slot, "West", device, payload + "x", null, null)).getBody().result()).isEqualTo("INVALID");
        jdbc.update("UPDATE ticket SET status = 'CANCELLED' WHERE id = ?", ticket);
        assertThat(controller.scan(staff, UUID.randomUUID(), scan).getBody().result()).isEqualTo("INVALID");
        assertThat(controller.manifest(staff, slot).getBody()).isEmpty();
    }

    @Test
    void concurrentDoorsAndOfflineRetriesProduceOnlyOneAdmission() throws Exception {
        var staff = user(tenant, "OWNER");
        var at = Instant.parse("2026-01-02T10:15:00Z");
        var first = new CheckInController.Scan(slot, "West", device, null, ticket, at);
        var second = new CheckInController.Scan(slot, "East", UUID.randomUUID(), payload, null, null);
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var left = pool.submit(() -> controller.scan(staff, a, first).getBody());
            var right = pool.submit(() -> controller.scan(staff, b, second).getBody());
            var one = left.get();
            var two = right.get();
            assertThat(List.of(one.result(), two.result())).containsExactlyInAnyOrder("VALID", "ALREADY_USED");
            assertThat(one.usedAt()).isEqualTo(two.usedAt());
            assertThat(one.door()).isEqualTo(two.door());
            assertThat(controller.scan(staff, a, first).getBody()).isEqualTo(one);
            assertThat(controller.scan(staff, b, second).getBody()).isEqualTo(two);
            if ("VALID".equals(one.result())) {
                assertThat(one.usedAt()).isEqualTo(at);
            }
        }
        assertThat(controller.manifest(staff, slot).getBody().getFirst().usedAt()).isNotNull();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM order_outbox WHERE tenant_id = ? AND message_key = ?
                    AND topic = 'tickets' AND body->>'type' = 'ticket.checked-in'
                    AND body->'payload'->>'orderId' = ?
                """, Integer.class, tenant, slot.toString(), order.toString())).isOne();
    }
}
