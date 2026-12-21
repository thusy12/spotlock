package dev.spotlock.booking;

import java.time.LocalDate;
import dev.spotlock.booking.adapter.in.messaging.WebhookListener;
import dev.spotlock.booking.adapter.out.persistence.WebhookSender;
import dev.spotlock.booking.adapter.out.persistence.WebhookStore;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.verify;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spotlock.outbox.enabled=false", "spring.kafka.listener.auto-startup=false",
        "spotlock.holds.expiry-initial-delay=PT1H", "spotlock.webhook.initial-delay=PT1H",
        "SPOTLOCK_NOTIFICATION_SECRET=local-notification-test-key-32-bytes"})
@Testcontainers
@AutoConfigureMockMvc
class ApiKeyIT {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;

    @Autowired JsonMapper json;
    @Autowired WebhookStore hooks;
    @Autowired WebhookListener listener;
    @MockitoBean WebhookSender sender;
    @MockitoBean JwtDecoder decoder;
    private final UUID tenant = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private UUID slot;

    @BeforeEach
    void setup() {
        slot = SlotFixture.createSlot(jdbc, tenant, "test-" + tenant);
        SlotFixture.createSlot(jdbc, other, "test-" + other);
        when(decoder.decode("owner")).thenReturn(user(tenant, "OWNER"));
        when(decoder.decode("manager")).thenReturn(user(tenant, "MANAGER"));
        when(decoder.decode("other")).thenReturn(user(other, "OWNER"));
    }

    private Jwt user(UUID business, String role) {
        return Jwt.withTokenValue("test").header("alg", "RS256").subject("alex")
                .claim("azp", "spotlock-web").claim("tenant_id", business.toString())
                .claim("realm_access", Map.of("roles", List.of(role))).build();
    }


    @Test
    void freeLimitAllowsReplayAndProUnlocksMoreKeys() throws Exception {
        var request = UUID.randomUUID();
        var input = json.writeValueAsString("sessions:read");
        issue(request, input, 201);
        issue(UUID.randomUUID(), input, 201);
        issue(UUID.randomUUID(), input, 201);
        issue(request, input, 200);
        mvc.perform(post("/api-keys").header("Authorization", "Bearer owner")
                .header("Idempotency-Key", UUID.randomUUID()).contentType("application/json")
                .content(json.writeValueAsString(Map.of("scopes", List.of("sessions:read")))))
                .andExpect(status().isConflict());
        jdbc.update("UPDATE tenant SET plan='PRO' WHERE id=?", tenant);
        issue(UUID.randomUUID(), input, 201);
        mvc.perform(get("/tenant/plan").header("Authorization", "Bearer owner"))
                .andExpect(jsonPath("$.activeKeys").value(4)).andExpect(jsonPath("$.webhooks").value(true));
    }

    @Test
    void webhooksAreScopedDeduplicatedRedactedAndRetried() throws Exception {
        var url = "https://events.example.org/orders";
        when(sender.permits(url)).thenReturn(true);
        mvc.perform(post("/webhook-subscriptions").header("Authorization","Bearer manager"))
                .andExpect(status().isForbidden());
        var request = UUID.randomUUID();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> hooks.create(tenant, request, url))
                .hasMessageContaining("403");
        jdbc.update("UPDATE tenant SET plan='PRO' WHERE id=?", tenant);
        var id = hooks.create(tenant, request, url).id();
        assertThat(hooks.create(tenant, request, url).signingKey()).isNull();
        var event = json.writeValueAsString(Map.of("version", 1, "type", "waitlist.offer-created",
                "tenantId", tenant, "eventId", UUID.randomUUID(), "occurredAt", java.time.Instant.now().plusSeconds(1),
                "payload", Map.of("slotId", slot, "token", "private", "email", "test@example.org")));
        listener.receive(event);
        listener.receive(event);
        assertThat(hooks.history(other)).isEmpty();
        assertThat(hooks.history(tenant)).hasSize(1);
        when(sender.send(eq(tenant),eq(id),eq(url),anyString())).thenReturn(false,true);
        listener.dispatch();
        var body = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(sender).send(eq(tenant),eq(id),eq(url),body.capture());
        assertThat(body.getValue()).contains(slot.toString()).doesNotContain("private","email","token");
        assertThat(hooks.due()).extracting(WebhookStore.Key::tenant).doesNotContain(tenant);
        jdbc.update("UPDATE webhook_delivery SET next_attempt=now() WHERE tenant_id=?", tenant);
        listener.dispatch();
        var result = hooks.history(tenant).getFirst();
        assertThat(result.status()).isEqualTo("SENT");
        assertThat(result.attempts()).isEqualTo(2);
        jdbc.update("""
                UPDATE webhook_delivery SET status='PENDING',next_attempt=now(),deadline=now()-interval '1 second'
                WHERE tenant_id=? AND id=?
                """, tenant, result.id());
        listener.dispatch();
        assertThat(hooks.history(tenant).getFirst().status()).isEqualTo("FAILED");
        var retry = UUID.randomUUID();
        hooks.replay(tenant, result.id(), retry);
        hooks.replay(tenant, result.id(), retry);
        listener.dispatch();
        assertThat(hooks.history(tenant).getFirst().status()).isEqualTo("SENT");
        hooks.remove(tenant, id);
        assertThat(hooks.list(tenant)).isEmpty();
    }

    @Test
    void onlyConvertedWaitlistSpotsCountAsRefills() throws Exception {
        var hold = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO booking_hold(tenant_id,id,slot_id,quantity,idempotency_key,expires_at,status)
                VALUES (?,?,?,2,'refilled',now(),'CONVERTED')
                """, tenant, hold, slot);
        jdbc.update("""
                INSERT INTO waitlist_entry(tenant_id,id,slot_id,email,quantity,request_key,status,hold_id,offer_token,expires_at)
                VALUES (?,gen_random_uuid(),?,'a@example.org',2,'a','ACCEPTED',?,gen_random_uuid(),now()),
                       (?,gen_random_uuid(),?,'b@example.org',1,'b','EXPIRED',null,gen_random_uuid(),now())
                """, tenant, slot, hold, tenant, slot);
        var day = LocalDate.now(java.time.ZoneOffset.UTC);
        mvc.perform(get("/reports/refills").header("Authorization","Bearer manager")
                .param("from", day.minusDays(1).toString()).param("to", day.plusDays(4).toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].offered").value(3))
                .andExpect(jsonPath("$[0].filled").value(2));
    }

    private record Key(UUID id, String token) {}

    private Key issue(UUID request, String scopes, int expected) throws Exception {
        var result = mvc.perform(post("/api-keys").header("Authorization", "Bearer owner")
                .header("Idempotency-Key", request).contentType("application/json")
                .content("{\"scopes\":[" + scopes + "]}"))
                .andExpect(status().is(expected)).andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse();
        return json.readValue(result.getContentAsString(), Key.class);
    }

    @Test
    void grantsOnlySelectedReadsAndRejectsRevokedKeyImmediately() throws Exception {
        var key = issue(UUID.randomUUID(), "\"sessions:read\"", 201);
        mvc.perform(get("/api/slots").param("from", LocalDate.now().minusDays(1).toString())
                        .param("to", LocalDate.now().plusDays(4).toString()).header("X-API-Key", key.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.slots.length()").value(1))
                .andExpect(jsonPath("$.slots[0].id").value(slot.toString()));
        mvc.perform(get("/internal/api-key").header("X-API-Key", key.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tenantId").value(tenant.toString()));
        mvc.perform(get("/api/slots/{id}", slot).header("X-API-Key", key.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(slot.toString()));
        mvc.perform(get("/api/slots/invalid/waitlist").header("X-API-Key", key.token()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api-keys").header("X-API-Key", key.token())).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api-keys/{id}", key.id()).header("Authorization", "Bearer other"))
                .andExpect(status().isNotFound());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(delete("/api-keys/{id}", key.id()).header("Authorization", "Bearer owner"))
                    .andExpect(status().isNoContent());
        }
        mvc.perform(get("/api/slots").header("X-API-Key", key.token())).andExpect(status().isUnauthorized());
    }

    @Test
    void neverReplaysSecretsOrAcceptsDifferentScopesForSameRequest() throws Exception {
        var request = UUID.randomUUID();
        var key = issue(request, "\"sessions:read\",\"waitlist:read\"", 201);
        var replay = issue(request, "\"waitlist:read\",\"sessions:read\"", 200);
        assertThat(replay.id()).isEqualTo(key.id());
        assertThat(replay.token()).isNull();
        var hash = jdbc.queryForObject("SELECT token_hash FROM business_api_key WHERE tenant_id = ? AND id = ?",
                String.class, tenant, key.id());
        assertThat(hash).matches("[0-9a-f]{64}");
        mvc.perform(get("/api-keys").header("Authorization", "Bearer owner"))
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].token").doesNotExist())
                .andExpect(jsonPath("$[0].tokenHash").doesNotExist());
        mvc.perform(get("/api-keys").header("Authorization", "Bearer other"))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(post("/api-keys").header("Authorization", "Bearer owner")
                        .header("Idempotency-Key", request).contentType("application/json")
                        .content("{\"scopes\":[\"sessions:read\"]}"))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/slots/{id}/waitlist", slot).header("X-API-Key", key.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.groups").value(0));
        var foreign = jdbc.queryForObject("SELECT id FROM slot WHERE tenant_id = ?", UUID.class, other);
        mvc.perform(get("/api/slots/{id}/waitlist", foreign).header("X-API-Key", key.token()))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsInvalidCredentialsAndChecksRoleBeforeParsingInput() throws Exception {
        mvc.perform(post("/api-keys").header("Authorization", "Bearer manager")).andExpect(status().isForbidden());
        mvc.perform(post("/api-keys").header("Authorization", "Bearer owner")
                        .header("Idempotency-Key", UUID.randomUUID()).contentType("application/json")
                        .content("{\"scopes\":[\"orders:write\"]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/slots")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/slots").header("X-API-Key", "slk_" + "0".repeat(64)))
                .andExpect(status().isUnauthorized());
    }
}
