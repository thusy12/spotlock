package dev.spotlock.booking;

import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.spotlock.booking.adapter.out.persistence.ScheduleStore;
import dev.spotlock.booking.domain.ScheduleDefinition;
import dev.spotlock.booking.domain.WeeklySchedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@DirtiesContext
@SpringBootTest(properties = {"spotlock.outbox.enabled=false", "spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class TenantVenueIsolationIT {
    private static final UUID TENANT_A = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID TENANT_B = UUID.fromString("00000000-0000-4000-8000-000000000002");

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ScheduleStore schedules;
    @Autowired private TransactionTemplate transactions;
    @MockitoBean private JwtDecoder decoder;

    @Test
    void anotherBusinessCannotReadVenueEvenWithoutSqlTenantFilter() throws Exception {
        when(decoder.decode("owner-a")).thenReturn(owner("owner-a", TENANT_A));
        when(decoder.decode("owner-b")).thenReturn(owner("owner-b", TENANT_B));
        createBusiness("owner-a", "business-a");
        createBusiness("owner-b", "business-b");

        String venuePath = mvc.perform(post("/venues").header("Authorization", "Bearer owner-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Studio","address":"1 Main Street","timeZone":"Asia/Colombo"}
                                """))
                .andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
        assertThat(venuePath).startsWith("/venues/");
        UUID venueId = UUID.fromString(venuePath.substring("/venues/".length()));

        mvc.perform(get(venuePath).header("Authorization", "Bearer owner-a"))
                .andExpect(status().isOk());
        mvc.perform(get(venuePath).header("Authorization", "Bearer owner-b"))
                .andExpect(status().isNotFound());


        String offeringBody = """
                {"venueId":"%s","type":"CLASS","status":"DRAFT","name":"Pottery","durationMinutes":60,
                 "capacity":8,"maxPerOrder":2,"priceTiers":[{"name":"Standard","amount":1250.50,"currency":"LKR"}]}
                """.formatted(venueId);
        String offeringPath = mvc.perform(post("/offerings").header("Authorization", "Bearer owner-a")
                        .contentType(MediaType.APPLICATION_JSON).content(offeringBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.priceTiers[0].price.amount").value(1250.50))
                .andExpect(jsonPath("$.priceTiers[0].price.currency").value("LKR"))
                .andExpect(jsonPath("$.waitlistEnabled").value(false))
                .andReturn().getResponse().getHeader("Location");
        assertThat(offeringPath).startsWith("/offerings/");
        mvc.perform(get(offeringPath).header("Authorization", "Bearer owner-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"));
        mvc.perform(get(offeringPath).header("Authorization", "Bearer owner-b"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/offerings").header("Authorization", "Bearer owner-b")
                        .contentType(MediaType.APPLICATION_JSON).content(offeringBody))
                .andExpect(status().isNotFound());

        mvc.perform(get("/public/business-a/offerings"))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get("/public/business-a" + offeringPath + "/availability")
                        .param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-02T00:00:00Z"))
                .andExpect(status().isNotFound());

        mvc.perform(put(offeringPath).header("Authorization", "Bearer owner-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(offeringBody.replace("CLASS", "TIMED_ENTRY").replace("DRAFT", "PUBLISHED")
                                .replace("Pottery", "Timed Gallery Entry")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("TIMED_ENTRY"));
        verifyScheduleRegeneration(offeringPath);
        verifyPublicAvailability(offeringPath);

        mvc.perform(delete(offeringPath).header("Authorization", "Bearer owner-b"))
                .andExpect(status().isNotFound());
        mvc.perform(delete(offeringPath).header("Authorization", "Bearer owner-a"))
                .andExpect(status().isNoContent());
        mvc.perform(get(offeringPath).header("Authorization", "Bearer owner-a"))
                .andExpect(status().isNotFound());

        transactions.executeWithoutResult(transaction -> {
            jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM venue", Long.class)).isZero();
            jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, TENANT_B.toString());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM venue WHERE id = ?", Long.class, venueId)).isZero();
        });
    }

    @Test
    void importSeatedEventAndReadBackItsPrivateMap() throws Exception {
        when(decoder.decode("hall")).thenReturn(owner("hall", UUID.randomUUID()));
        when(decoder.decode("outside")).thenReturn(owner("outside", UUID.randomUUID()));
        createBusiness("hall", "concert-hall");
        createBusiness("outside", "other-hall");
        String venue = mvc.perform(post("/venues").header("Authorization", "Bearer hall")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Hall","address":"Colombo","timeZone":"Asia/Colombo"}
                                """))
                .andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
        String body;
        try (var example = getClass().getResourceAsStream("/seated-event.json")) {
            assertThat(example).isNotNull();
            body = new String(example.readAllBytes(), StandardCharsets.UTF_8)
                    .replace(new UUID(0, 0).toString(), venue.substring("/venues/".length()));
        }
        String path = mvc.perform(post("/offerings").header("Authorization", "Bearer hall")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
        mvc.perform(get(path).header("Authorization", "Bearer hall"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.seatMap.length()").value(6))
                .andExpect(jsonPath("$.seatMap[0].accessible").value(true))
                .andExpect(jsonPath("$.seatMap[1].accessible").value(false))
                .andExpect(jsonPath("$.seatMap[0].zone").value("Premium"))
                .andExpect(jsonPath("$.seatMap[4].section").value("Balcony"));
        mvc.perform(get(path).header("Authorization", "Bearer outside")).andExpect(status().isNotFound());
        mvc.perform(put(path).header("Authorization", "Bearer hall")
                        .contentType(MediaType.APPLICATION_JSON).content(body.replace("Balcony", "Upper")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.seatMap[4].section").value("Upper"));
        String published = body.replace("\"type\":", "\"status\": \"PUBLISHED\", \"type\":");
        mvc.perform(put(path).header("Authorization", "Bearer hall")
                        .contentType(MediaType.APPLICATION_JSON).content(published))
                .andExpect(status().isOk());
        mvc.perform(put(path).header("Authorization", "Bearer hall")
                        .contentType(MediaType.APPLICATION_JSON).content(published.replace("Balcony", "Gallery")))
                .andExpect(status().isConflict());
        rejectInvalidMaps(body);
    }

    private void rejectInvalidMaps(String body) throws Exception {
        for (String invalid : List.of(
                body.replace("F-A2", "F-A1"),
                body.replace("Balcony", "Floor"),
                body.replace("\"zone\": \"Premium\"", "\"zone\": \"Unknown\""),
                body.replace("\"capacity\": 6", "\"capacity\": 7"),
                body.replace("\"seatMap\"", "\"ignoredMap\""),
                body.replace("SEATED_EVENT", "CLASS"),
                body.replace("\"type\":", "\"waitlistEnabled\": true, \"type\":"))) {
            mvc.perform(post("/offerings").header("Authorization", "Bearer hall")
                            .contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest());
        }
    }

    private void verifyScheduleRegeneration(String offeringPath) throws Exception {
        UUID offeringId = UUID.fromString(offeringPath.substring("/offerings/".length()));
        ZoneId zone = ZoneId.of("Asia/Colombo");
        Instant now = Instant.now();
        LocalDate today = now.atZone(zone).toLocalDate();
        LocalDate yesterday = today.minusDays(1);
        LocalDate tomorrow = today.plusDays(1);

        Map<DayOfWeek, Set<LocalTime>> daily = new EnumMap<>(DayOfWeek.class);
        for (var day : DayOfWeek.values()) {
            daily.put(day, Set.of(LocalTime.of(9, 0)));
        }
        assertThat(schedules.replace(TENANT_A, offeringId,
                new ScheduleDefinition(new WeeklySchedule(yesterday, today.plusDays(130), 1, daily), Set.of(), Map.of()),
                yesterday.atStartOfDay(zone).toInstant())).isTrue();

        OffsetDateTime oldStart = yesterday.atTime(9, 0).atZone(zone).toOffsetDateTime();
        UUID pastId = jdbc.queryForObject("SELECT id FROM slot WHERE tenant_id = ? AND offering_id = ? AND starts_at = ?",
                UUID.class, TENANT_A, offeringId, oldStart);

        String scheduleBody = """
                {"recurrence":{"validFrom":"%s","validThrough":"%s","intervalWeeks":1,
                  "startTimes":{"MONDAY":["10:00"],"TUESDAY":["10:00"],"WEDNESDAY":["10:00"],
                  "THURSDAY":["10:00"],"FRIDAY":["10:00"],"SATURDAY":["10:00"],"SUNDAY":["10:00"]}},
                 "blackoutDates":["%s"],"slotExceptions":{"%sT11:00:00":{"action":"ADD","capacity":4}}}
                """.formatted(yesterday, today.plusDays(130), tomorrow, tomorrow);
        mvc.perform(put(offeringPath + "/schedule").header("Authorization", "Bearer owner-b")
                        .contentType(MediaType.APPLICATION_JSON).content(scheduleBody))
                .andExpect(status().isNotFound());
        mvc.perform(put(offeringPath + "/schedule").header("Authorization", "Bearer owner-a")
                        .contentType(MediaType.APPLICATION_JSON).content(scheduleBody))
                .andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("SELECT id FROM slot WHERE tenant_id = ? AND offering_id = ? AND starts_at = ?",
                UUID.class, TENANT_A, offeringId, oldStart)).isEqualTo(pastId);
        assertThat(jdbc.queryForObject("""
                SELECT starts_at FROM slot WHERE tenant_id = ? AND offering_id = ?
                AND starts_at >= ? AND starts_at < ?
                """, OffsetDateTime.class, TENANT_A, offeringId, tomorrow.atStartOfDay(zone).toOffsetDateTime(),
                tomorrow.plusDays(1).atStartOfDay(zone).toOffsetDateTime()).toInstant())
                .isEqualTo(tomorrow.atTime(11, 0).atZone(zone).toInstant());

        Instant nextMidnight = tomorrow.atStartOfDay(zone).toInstant();
        var key = new ScheduleStore.ScheduleKey(TENANT_A, offeringId);
        assertThat(schedules.due(nextMidnight)).contains(key);
        schedules.refresh(key, nextMidnight);
        assertThat(jdbc.queryForObject("SELECT max(starts_at) FROM slot WHERE tenant_id = ? AND offering_id = ?",
                OffsetDateTime.class, TENANT_A, offeringId).toInstant())
                .isEqualTo(today.plusDays(120).atTime(10, 0).atZone(zone).toInstant());
        assertThat(schedules.due(nextMidnight)).doesNotContain(key);
    }

    private void verifySlotReport(LocalDate day, UUID offering, UUID slot) throws Exception {
        String path = "/slots?from=" + day + "&to=" + day.plusDays(1) + "&offeringId=" + offering;
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", "Bearer owner-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timeZone").value("Asia/Colombo"))
                .andExpect(jsonPath("$.slots.length()").value(1))
                .andExpect(jsonPath("$.slots[0].id").value(slot.toString()))
                .andExpect(jsonPath("$.slots[0].sold").value(2))
                .andExpect(jsonPath("$.slots[0].held").value(1))
                .andExpect(jsonPath("$.slots[0].capacity").value(4));
        mvc.perform(get(path).header("Authorization", "Bearer owner-b").header("X-Tenant-Id", TENANT_A))
                .andExpect(status().isOk()).andExpect(jsonPath("$.slots").isEmpty());
        mvc.perform(get("/slots").param("from", day.toString()).param("to", day.plusDays(32).toString())
                        .header("Authorization", "Bearer owner-a"))
                .andExpect(status().isBadRequest());
    }

    private void verifyPublicAvailability(String offeringPath) throws Exception {
        var zone = ZoneId.of("Asia/Colombo");
        var tomorrow = LocalDate.now(zone).plusDays(1);
        var from = tomorrow.atStartOfDay(zone).toOffsetDateTime();
        var to = tomorrow.plusDays(1).atStartOfDay(zone).toOffsetDateTime();
        UUID offeringId = UUID.fromString(offeringPath.substring("/offerings/".length()));
        String path = "/public/business-a" + offeringPath + "/availability";

        UUID slotId = jdbc.queryForObject("""
                UPDATE slot SET held = 1, sold = 2
                WHERE tenant_id = ? AND offering_id = ? AND starts_at >= ? AND starts_at < ?
                RETURNING id
                """, UUID.class, TENANT_A, offeringId, from, to);

        verifySlotReport(tomorrow, offeringId, slotId);
        mvc.perform(get("/public/business-a/offerings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(offeringId.toString()))
                .andExpect(jsonPath("$[0].priceTiers[0].price.currency").value("LKR"));
        mvc.perform(get(path).param("from", from.toString()).param("to", to.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timeZone").value("Asia/Colombo"))
                .andExpect(jsonPath("$.slots.length()").value(1))
                .andExpect(jsonPath("$.slots[0].slotId").value(slotId.toString()))
                .andExpect(jsonPath("$.slots[0].remainingCapacity").value(1));
        mvc.perform(get(path).param("from", to.toString()).param("to", to.toString()))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/public/business-b" + offeringPath + "/availability")
                        .param("from", from.toString()).param("to", to.toString()))
                .andExpect(status().isNotFound());

        jdbc.update("UPDATE slot SET status = 'CANCELLED' WHERE tenant_id = ? AND id = ?", TENANT_A, slotId);
        mvc.perform(get(path).param("from", from.toString()).param("to", to.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.slots").isEmpty());
    }

    @Test
    void concurrentHoldRequestsNeverOversellAndRetriesReuseTheOriginalHold() throws Exception {
        UUID tenant = UUID.randomUUID();
        when(decoder.decode("hold-owner")).thenReturn(owner("hold-owner", tenant));
        String slug = "hold-test";
        createBusiness("hold-owner", slug);

        UUID venueId = UUID.randomUUID();
        UUID offeringId = UUID.randomUUID();
        UUID capacitySlot = UUID.randomUUID();
        UUID retrySlot = UUID.randomUUID();
        jdbc.update("INSERT INTO venue (tenant_id, id, name, address, time_zone) VALUES (?, ?, ?, ?, ?)",
                tenant, venueId, "Studio", "1 Main Street", "Asia/Colombo");
        jdbc.update("""
                INSERT INTO offering (tenant_id, id, venue_id, type, name, duration_minutes,
                    capacity, max_per_order, status, price_tiers)
                VALUES (?, ?, ?, 'CLASS', 'Pottery', 60, 50, 4, 'PUBLISHED', '[]'::jsonb)
                """, tenant, offeringId, venueId);
        OffsetDateTime start = OffsetDateTime.now().plusDays(1);
        for (var slot : List.of(capacitySlot, retrySlot)) {
            jdbc.update("""
                    INSERT INTO slot (tenant_id, id, offering_id, starts_at, ends_at, capacity, status)
                    VALUES (?, ?, ?, ?, ?, 50, 'OPEN')
                    """, tenant, slot, offeringId, start, start.plusHours(1));
            start = start.plusHours(2);
        }

        String path = "/public/" + slug + "/holds";
        assertThat(attemptHold(path, retrySlot, "over-limit", 5).status()).isEqualTo(409);
        try (var pool = Executors.newFixedThreadPool(48)) {
            var requests = new ArrayList<Callable<HoldAttempt>>();
            for (int i = 0; i < 1000; i++) {
                String key = "capacity-" + i;
                requests.add(() -> attemptHold(path, capacitySlot, key, 1));
            }
            var results = new ArrayList<HoldAttempt>();
            for (var result : pool.invokeAll(requests, 120, TimeUnit.SECONDS)) {
                results.add(result.get());
            }
            assertThat(results.stream().filter(result -> result.status() == 201)).hasSize(50);
            assertThat(results.stream().filter(result -> result.status() == 409)).hasSize(950);
            assertThat(jdbc.queryForObject("SELECT held FROM slot WHERE tenant_id = ? AND id = ?",
                    Integer.class, tenant, capacitySlot)).isEqualTo(50);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_hold WHERE tenant_id = ? AND slot_id = ?",
                    Long.class, tenant, capacitySlot)).isEqualTo(50L);

            requests.clear();
            for (int i = 0; i < 20; i++) {
                requests.add(() -> attemptHold(path, retrySlot, "repeat-key", 2));
            }
            results.clear();
            for (var result : pool.invokeAll(requests, 30, TimeUnit.SECONDS)) {
                results.add(result.get());
            }
            assertThat(results).allSatisfy(result -> {
                assertThat(result.status()).isEqualTo(201);
                assertThat(result.body()).isEqualTo(results.getFirst().body());
            });
            assertThat(attemptHold(path, retrySlot, "repeat-key", 1).status()).isEqualTo(409);
            assertThat(jdbc.queryForObject("SELECT held FROM slot WHERE tenant_id = ? AND id = ?",
                    Integer.class, tenant, retrySlot)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_hold WHERE tenant_id = ? AND slot_id = ?",
                    Long.class, tenant, retrySlot)).isEqualTo(1L);
        }

        var holdId = jdbc.queryForObject("SELECT id FROM booking_hold WHERE tenant_id = ? AND slot_id = ?",
                UUID.class, tenant, retrySlot);
        var lookup = "/internal/holds/" + holdId;
        when(decoder.decode("checkout-service")).thenReturn(Jwt.withTokenValue("checkout-service")
                .header("alg", "RS256").subject("service-account-order-service")
                .claim("azp", "order-service").audience(List.of("booking-service")).build());
        when(decoder.decode("wrong-audience")).thenReturn(Jwt.withTokenValue("wrong-audience")
                .header("alg", "RS256").subject("service-account-order-service")
                .claim("azp", "order-service").audience(List.of("other-service")).build());
        mvc.perform(get(lookup)).andExpect(status().isUnauthorized());
        mvc.perform(get(lookup).header("Authorization", "Bearer hold-owner")).andExpect(status().isForbidden());
        mvc.perform(get(lookup).header("Authorization", "Bearer wrong-audience")).andExpect(status().isForbidden());
        mvc.perform(get(lookup).header("Authorization", "Bearer checkout-service"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(tenant.toString()))
                .andExpect(jsonPath("$.maxPerOrder").value(4))
                .andExpect(jsonPath("$.quantity").value(2));
        jdbc.update("UPDATE booking_hold SET expires_at = clock_timestamp() WHERE tenant_id = ? AND id = ?",
                tenant, holdId);
        mvc.perform(get(lookup).header("Authorization", "Bearer checkout-service")).andExpect(status().isNotFound());
    }

    private HoldAttempt attemptHold(String path, UUID slot, String key, int quantity) throws Exception {
        var response = mvc.perform(post(path).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"slotId":"%s","quantity":%d}
                                """.formatted(slot, quantity)))
                .andReturn().getResponse();
        return new HoldAttempt(response.getStatus(), response.getContentAsString());
    }

    private record HoldAttempt(int status, String body) {}

    private void createBusiness(String token, String slug) throws Exception {
        mvc.perform(post("/tenants").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"slug":"%s","name":"Test Business","country":"LK","currency":"LKR","timeZone":"Asia/Colombo"}
                                """.formatted(slug)))
                .andExpect(status().isCreated());
    }

    private static Jwt owner(String token, UUID tenantId) {
        return Jwt.withTokenValue(token).header("alg", "RS256").subject(token)
                .claim("azp", "spotlock-web")
                .claim("tenant_id", tenantId.toString())
                .claim("realm_access", Map.of("roles", List.of("OWNER")))
                .build();
    }
}
