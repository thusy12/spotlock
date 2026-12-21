package dev.spotlock.ai;

import java.time.Instant;
import dev.spotlock.ai.application.port.out.AssistantPort;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@SpringBootTest(properties = {"spring.kafka.admin.auto-create=false", "spring.kafka.listener.auto-startup=false"})
class PredictionIT {
    @Container static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired FeatureStore store;
    @Autowired PredictionService predictions;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired WebApplicationContext context;
    @Autowired JsonMapper json;
    @MockitoBean JwtDecoder decoder;

    private static final String PATH = "/predictions/no-show";
    private final UUID tenant = UUID.randomUUID();
    private final UUID slot = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private final Instant now = Instant.now();
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class)).build();
        when(decoder.decode("owner")).thenReturn(user(tenant, "OWNER"));
        when(decoder.decode("staff")).thenReturn(user(tenant, "STAFF"));
        when(decoder.decode("guest")).thenReturn(user(tenant, "GUEST"));
        when(decoder.decode("other")).thenReturn(user(UUID.randomUUID(), "MANAGER"));
        seed(order, now.plusSeconds(7200));
    }

    private Jwt user(UUID business, String role) {
        return Jwt.withTokenValue("demo").header("alg", "RS256").subject(role)
                .claim("azp", "spotlock-web").claim("tenant_id", business.toString())
                .claim("realm_access", Map.of("roles", List.of(role))).build();
    }

    private void seed(UUID id, Instant start) {
        var hold = UUID.randomUUID();
        var confirmed = start.minusSeconds(86400);
        store.record(new FeatureEvent(tenant, UUID.randomUUID(), "hold.created", hold, slot, hold,
                null, 1, confirmed.minusSeconds(80), null, null));
        store.record(new FeatureEvent(tenant, UUID.randomUUID(), "order.confirmed", id, slot, hold,
                id, 1, confirmed, start, start.plusSeconds(3600)));
        store.record(new FeatureEvent(tenant, UUID.randomUUID(), "hold.converted", hold, slot, hold,
                id, 1, confirmed, start, start.plusSeconds(3600)));
    }

    @Test
    void configuredAssistantIsTenantBoundAndRetriesDoNotGenerateAnotherDraft() {
        var providers = new StaticListableBeanFactory();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        providers.addBean("stub", (AssistantPort) (model, prompt) -> "draft " + calls.incrementAndGet());
        var controller = new AssistantController(jdbc, providers.getBeanProvider(AssistantPort.class),
                tenant.toString(), "fixture");
        var request = UUID.randomUUID();
        var message = new AssistantController.Message("Explain these numbers.");
        var owner = user(tenant, "OWNER");
        for (int i = 0; i < 2; i++) {
            var result = transactions.execute(tx -> controller.draft(owner, message, request));
            assertThat(result.draft()).isEqualTo("draft 1");
        }
        assertThatThrownBy(() -> transactions.execute(tx -> controller.draft(owner,
                new AssistantController.Message("Another request"), request)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
        assertThatThrownBy(() -> controller.draft(user(UUID.randomUUID(), "OWNER"), message, request))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        assertThat(calls.get()).isOne();
        assertThat(predictions.usage(tenant)).singleElement().satisfies(row -> assertThat(row.drafts()).isOne());
        assertThat(predictions.usage(UUID.randomUUID())).isEmpty();
    }

    @Test
    void disabledAssistantRequiresManagerAndReturnsNotFound() throws Exception {
        mvc.perform(post("/assistant/messages").header("Authorization", "Bearer staff"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/assistant/messages").header("Authorization", "Bearer owner"))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsUnauthorizedAndCrossTenantRequestsBeforeScoring() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH).header("Authorization", "Bearer guest")).andExpect(status().isForbidden());
        mvc.perform(get(PATH).param("slotId", slot.toString()).header("Authorization", "Bearer other"))
                .andExpect(status().isNotFound());
        assertThat(audits(tenant)).isEmpty();
    }

    @Test
    void scoreMatchesAuditAndOnlyRequesterCanReviewOnce() throws Exception {
        var response = mvc.perform(get(PATH).param("slotId", slot.toString()).param("orderId", order.toString())
                .header("Authorization", "Bearer owner")).andExpect(status().isOk()).andReturn().getResponse();
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        var risk = json.readTree(response.getContentAsString()).get(0);
        assertThat(predictions.sessionRisks(tenant, List.of(slot))).singleElement()
                .satisfies(row -> assertThat(row.averageProbability()).isEqualTo(risk.get("probability").asDouble()));
        assertThat(predictions.sessionRisks(UUID.randomUUID(), List.of(slot))).isEmpty();
        var audit = audits(tenant).getFirst();
        assertThat(audit).containsEntry("order_id", order).containsEntry("requested_by", "OWNER")
                .containsEntry("training_source", "SYNTHETIC").containsEntry("decision", null);
        assertThat(audit.get("id").toString()).isEqualTo(risk.get("auditId").asString());
        assertThat(audit.get("probability")).isEqualTo(risk.get("probability").asDouble());
        assertThat(audit.get("model_version")).isEqualTo(risk.get("modelVersion").asString());
        assertThat(audit.get("input_hash").toString()).matches("[a-f0-9]{64}");
        assertThat(risk.get("reasons").size()).isEqualTo(2);
        assertThat(json.readTree(audit.get("reasons").toString())).isEqualTo(risk.get("reasons"));
        assertThat(audits(UUID.randomUUID())).isEmpty();

        var path = "/predictions/" + audit.get("id") + "/decision";
        var key = UUID.randomUUID();
        for (String user : List.of("other", "staff")) {
            mvc.perform(post(path).header("Authorization", "Bearer " + user)
                    .header("Idempotency-Key", key).param("decision", "USEFUL")).andExpect(status().isNotFound());
        }
        var review = post(path).header("Authorization", "Bearer owner").header("Idempotency-Key", key)
                .param("decision", "USEFUL");
        mvc.perform(review).andExpect(status().isNoContent());
        mvc.perform(review).andExpect(status().isNoContent());
        mvc.perform(post(path).header("Authorization", "Bearer owner").header("Idempotency-Key", key)
                .param("decision", "DISMISSED")).andExpect(status().isConflict());
        assertThat(audits(tenant)).singleElement().satisfies(row -> assertThat(row).containsEntry("decision", "USEFUL"));
    }

    @Test
    void usesOnlyMatureHistoryWithEvidenceOfScanning() throws Exception {
        var past = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO feature_event (tenant_id, event_id, kind, subject_id, slot_id, hold_id, order_id,
                    quantity, occurred_at, starts_at, ends_at)
                SELECT ?, gen_random_uuid(), event.kind, CASE WHEN event.kind = 'order.confirmed'
                    THEN sample.booking ELSE sample.hold END, ?, sample.hold, sample.booking,
                    1 + sample.n % 4, now() - interval '5 days' - event.delay,
                    now() - interval '4 days', now() - interval '3 days'
                FROM (SELECT n, gen_random_uuid() AS booking, gen_random_uuid() AS hold
                      FROM generate_series(1, 100) n) sample
                CROSS JOIN (VALUES ('hold.created', interval '1 minute'),
                    ('order.confirmed', interval '0'), ('hold.converted', interval '0')) event(kind, delay)
                """, tenant, past);
        jdbc.update("""
                INSERT INTO feature_event (tenant_id, event_id, kind, subject_id, slot_id, order_id, quantity, occurred_at)
                SELECT tenant_id, gen_random_uuid(), 'ticket.checked-in', gen_random_uuid(), slot_id, order_id,
                    1, now() - interval '4 days' FROM feature_event
                WHERE tenant_id = ? AND slot_id = ? AND kind = 'order.confirmed' LIMIT 60
                """, tenant, past);
        mvc.perform(get(PATH).param("slotId", slot.toString()).header("Authorization", "Bearer staff"))
                .andExpect(status().isOk());
        assertThat(audits(tenant)).singleElement().satisfies(row -> assertThat(row).containsEntry("training_source", "TENANT"));
        var entry = UUID.randomUUID();
        store.record(new FeatureEvent(tenant, UUID.randomUUID(), "waitlist.joined", entry, slot,
                null, null, 2, now, null, null));
        var path = "/internal/waitlist-estimates";
        mvc.perform(get(path).header("Authorization", "Bearer staff")).andExpect(status().isForbidden());
        var response = mvc.perform(get(path).header("Authorization", "Bearer owner").param("slotId", slot.toString()))
                .andExpect(status().isOk()).andReturn().getResponse();
        var estimate = json.readTree(response.getContentAsString()).get(0);
        assertThat(estimate.get("entryId").asString()).isEqualTo(entry.toString());
        assertThat(estimate.get("attendance").asDouble()).isBetween(0.0, 1.0);
    }

    @Test
    void skipsCancelledUsedAndPastBookings() throws Exception {
        seed(UUID.randomUUID(), now.minusSeconds(10000));
        var second = UUID.randomUUID();
        seed(second, now.plusSeconds(7200));
        store.record(new FeatureEvent(tenant, UUID.randomUUID(), "ticket.checked-in", UUID.randomUUID(), slot,
                null, order, 1, now, null, null));
        store.record(new FeatureEvent(tenant, UUID.randomUUID(), "order.cancelled", second, slot,
                null, second, 1, now, null, null));
        mvc.perform(get(PATH).param("slotId", slot.toString()).header("Authorization", "Bearer staff"))
                .andExpect(status().isNotFound());
        assertThat(audits(tenant)).isEmpty();
    }

    private List<Map<String, Object>> audits(UUID business) {
        return transactions.execute(status -> {
            jdbc.execute("SET LOCAL ROLE spotlock_ai_runtime");
            jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, business.toString());
            return jdbc.queryForList("SELECT * FROM prediction_audit WHERE order_id = ?", order);
        });
    }
}
