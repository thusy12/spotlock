package dev.spotlock.booking;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import dev.spotlock.booking.adapter.out.persistence.AttendanceClient;
import dev.spotlock.booking.adapter.out.persistence.SuggestionStore;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

import dev.spotlock.booking.adapter.out.persistence.HoldLifecycle;
import dev.spotlock.booking.adapter.out.persistence.HoldStore;
import dev.spotlock.booking.adapter.out.persistence.WaitlistStore;
import dev.spotlock.booking.adapter.out.persistence.ScheduleStore;
import dev.spotlock.booking.domain.ScheduleDefinition;
import dev.spotlock.booking.domain.WeeklySchedule;
import dev.spotlock.events.OrderConfirmed;

import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"spotlock.outbox.enabled=false", "spring.kafka.listener.auto-startup=false",
        "spotlock.holds.expiry-initial-delay=PT1H",
        "SPOTLOCK_NOTIFICATION_SECRET=local-notification-test-key-32-bytes"})
@Testcontainers
@AutoConfigureMockMvc
class SuggestionIT {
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
    @Autowired HoldStore holds;
    @Autowired WaitlistStore waitlist;
    @Autowired HoldLifecycle lifecycle;
    @Autowired SuggestionStore suggestions;
    @Autowired ScheduleStore schedules;
    @Autowired JsonMapper json;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean AttendanceClient attendance;

    private final UUID tenant = UUID.randomUUID();
    private final String slug = "test-" + tenant;
    private UUID slot;
    private UUID offering;
    private OrderConfirmed order;

    @BeforeEach
    void setup() {
        slot = SlotFixture.createSlot(jdbc, tenant, slug);
        offering = jdbc.queryForObject("SELECT offering_id FROM slot WHERE tenant_id = ? AND id = ?",
                UUID.class, tenant, slot);
        var day = LocalDate.now(ZoneId.of("Asia/Colombo")).plusDays(3);
        var start = day.atTime(LocalTime.NOON).atZone(ZoneId.of("Asia/Colombo"));
        jdbc.update("UPDATE slot SET starts_at = ?, ends_at = ? WHERE tenant_id = ? AND id = ?",
                start.toOffsetDateTime(), start.plusHours(1).toOffsetDateTime(), tenant, slot);
        var weekly = new WeeklySchedule(day, day, 1, Map.of(day.getDayOfWeek(), Set.of(LocalTime.NOON)));
        schedules.replace(tenant, offering, new ScheduleDefinition(weekly, Set.of(), Map.of()), Instant.now());
        var hold = holds.reserve(slug, slot, 4, "sale");
        order = new OrderConfirmed(UUID.randomUUID(), hold.holdId(), slot, 4);
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant, order)).isTrue();
        waitlist.join(slug, slot, 3, "first@example.org", "a");
        waitlist.join(slug, slot, 2, "second@example.org", "b");
        when(decoder.decode("manager")).thenReturn(user(tenant, "MANAGER"));
        when(decoder.decode("staff")).thenReturn(user(tenant, "STAFF"));
        when(decoder.decode("other")).thenReturn(user(UUID.randomUUID(), "OWNER"));
    }

    private Jwt user(UUID business, String role) {
        return Jwt.withTokenValue("test").header("alg", "RS256").subject("alex")
                .claim("azp", "spotlock-web").claim("tenant_id", business.toString())
                .claim("realm_access", Map.of("roles", List.of(role))).build();
    }

    @Test
    void previewIsAdvisoryAndOnlyManagerCanApplyPriority() throws Exception {
        mvc.perform(get("/suggestions").header("Authorization", "Bearer staff")).andExpect(status().isForbidden());
        var response = mvc.perform(get("/suggestions").header("Authorization", "Bearer manager")
                .param("slotId", slot.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.waiting").value(5)).andExpect(jsonPath("$.ranking.groups[0].position").value(2))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("@example.org");
        var preview = json.readValue(response.getContentAsString(), SuggestionStore.Preview.class);
        assertThat(preview.session()).isNotNull();
        assertThat(countSlots()).isOne();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM waitlist_entry WHERE tenant_id = ? AND status = 'WAITING' AND approved_rank IS NULL
                """, Integer.class, tenant)).isEqualTo(2);
        var path = "/suggestions/" + preview.ranking().id() + "/apply";
        var key = UUID.randomUUID();
        mvc.perform(post(path).header("Authorization", "Bearer staff")).andExpect(status().isForbidden());
        mvc.perform(post(path).header("Authorization", "Bearer other").header("Idempotency-Key", key))
                .andExpect(status().isNotFound());
        var request = post(path).header("Authorization", "Bearer manager").header("Idempotency-Key", key);
        mvc.perform(request).andExpect(status().isNoContent());
        mvc.perform(request).andExpect(status().isNoContent());
        assertThat(countSlots()).isOne();
        assertThat(jdbc.queryForObject("SELECT sold FROM slot WHERE tenant_id = ? AND id = ?",
                Integer.class, tenant, slot)).isEqualTo(4);
        assertThat(lifecycle.cancelSale(tenant, order)).isTrue();
        assertThat(offered()).isEqualTo("second@example.org");
    }

    @Test
    void previewAlonePreservesFifoAndChangedQueueInvalidatesApproval() {
        var preview = suggestions.preview(tenant, "alex", slot, List.of());
        waitlist.join(slug, slot, 1, "third@example.org", "c");
        assertThatThrownBy(() -> suggestions.apply(tenant, "alex", preview.ranking().id(), UUID.randomUUID()))
                .hasMessageContaining("409");
        lifecycle.cancelSale(tenant, order);
        assertThat(offered()).isEqualTo("first@example.org");
    }

    @Test
    void completeTenantScoresOverrideFitOnlyAfterApproval() {
        var scores = jdbc.query("""
                SELECT id, quantity FROM waitlist_entry WHERE tenant_id = ? ORDER BY position_id
                """, (rs, i) -> new AttendanceClient.Estimate(rs.getObject(1, UUID.class),
                rs.getInt(2) == 3 ? 0.91 : 0.65, "tenant-v1"), tenant);
        var ranking = suggestions.preview(tenant, "alex", slot, scores).ranking();
        assertThat(ranking.groups().getFirst().attendance()).isEqualTo(0.91);
        assertThat(ranking.groups().getFirst().position()).isOne();
        assertThat(suggestions.preview(tenant, "alex", slot, List.of(scores.getFirst())).ranking().groups())
                .allMatch(group -> group.attendance() == null);
    }

    @Test
    void onlyTheReviewerMayApplyBeforeExpiry() {
        var proposal = suggestions.preview(tenant, "alex", slot, List.of()).session();
        var key = UUID.randomUUID();
        assertThatThrownBy(() -> suggestions.apply(tenant, "sam", proposal.id(), key)).hasMessageContaining("404");
        jdbc.update("""
                UPDATE suggestion_audit SET created_at = now() - interval '11 minutes'
                WHERE tenant_id = ? AND id = ?
                """, tenant, proposal.id());
        assertThatThrownBy(() -> suggestions.apply(tenant, "alex", proposal.id(), key)).hasMessageContaining("409");
        assertThat(countSlots()).isOne();
    }

    @Test
    void aNewVenueConflictBlocksAnAlreadyReviewedSession() {
        var proposal = suggestions.preview(tenant, "alex", slot, List.of()).session();
        jdbc.update("""
                INSERT INTO slot (tenant_id, id, offering_id, starts_at, ends_at, capacity, status)
                VALUES (?, ?, ?, ?, ?, 4, 'OPEN')
                """, tenant, UUID.randomUUID(), offering, java.sql.Timestamp.from(proposal.start().plusSeconds(60)),
                java.sql.Timestamp.from(proposal.end()));
        assertThatThrownBy(() -> suggestions.apply(tenant, "alex", proposal.id(), UUID.randomUUID()))
                .hasMessageContaining("409");
        assertThat(countSlots()).isEqualTo(2);
        assertThat(suggestions.preview(tenant, "alex", slot, List.of()).session()).isNull();
    }

    @Test
    void concurrentApprovalsCreateOneSessionAndSurviveRefresh() throws Exception {
        var preview = suggestions.preview(tenant, "alex", slot, List.of());
        var key = UUID.randomUUID();
        race(() -> suggestions.apply(tenant, "alex", preview.session().id(), key));
        assertThat(countSlots()).isEqualTo(2);
        assertThat(suggestions.preview(tenant, "alex", slot, List.of()).session()).isNull();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM booking_outbox WHERE tenant_id = ? AND body->>'type' = 'slot.created'
                """, Integer.class, tenant)).isOne();
        jdbc.update("UPDATE offering_schedule SET refresh_after = now() WHERE tenant_id = ?", tenant);
        schedules.refresh(new ScheduleStore.ScheduleKey(tenant, offering), Instant.now().plusSeconds(2));
        assertThat(countSlots()).isEqualTo(2);
        assertThatThrownBy(() -> suggestions.apply(tenant, "alex", preview.session().id(), UUID.randomUUID()))
                .hasMessageContaining("409");
    }

    private int countSlots() {
        return jdbc.queryForObject("SELECT count(*) FROM slot WHERE tenant_id = ? AND status = 'OPEN'",
                Integer.class, tenant);
    }

    private String offered() {
        return jdbc.queryForObject("""
                SELECT email FROM waitlist_entry WHERE tenant_id = ? AND status = 'OFFERED' ORDER BY quantity DESC LIMIT 1
                """, String.class, tenant);
    }

    private void race(Runnable action) throws Exception {
        try (var pool = Executors.newFixedThreadPool(3)) {
            var start = new java.util.concurrent.CyclicBarrier(3);
            Callable<Void> run = () -> {
                start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                action.run();
                return null;
            };
            for (var result : pool.invokeAll(List.of(run, run, run))) {
                result.get();
            }
        }
    }
}
