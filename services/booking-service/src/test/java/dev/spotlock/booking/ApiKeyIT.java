package dev.spotlock.booking;

import java.time.LocalDate;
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
        "spotlock.holds.expiry-initial-delay=PT1H",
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
