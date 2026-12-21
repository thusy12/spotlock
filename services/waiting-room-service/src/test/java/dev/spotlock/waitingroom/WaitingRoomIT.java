package dev.spotlock.waitingroom;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@SpringBootTest(properties = "spotlock.admissions.scheduled=false")
@AutoConfigureMockMvc
class WaitingRoomIT {
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry properties) {
        properties.add("SPOTLOCK_ADMISSION_SECRET", () -> UUID.randomUUID().toString());
        properties.add("spring.data.redis.host", REDIS::getHost);
        properties.add("spring.data.redis.port", REDIS::getFirstMappedPort);
    }

    @Autowired private AdmissionScheduler scheduler;
    @Autowired private SaleQueue queue;
    @Autowired private SaleStore sales;
    @Autowired private StringRedisTemplate redis;
    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @MockitoBean private JwtDecoder decoder;
    @MockitoBean private OfferingLookup offerings;

    private final UUID tenant = UUID.randomUUID();
    private final UUID offering = UUID.randomUUID();
    private final String request = UUID.randomUUID().toString();
    private UUID sale;

    @AfterEach
    void clean() {
        if (sale != null) {
            redis.delete(SaleStore.keys(sale).subList(0, 5));
            redis.opsForZSet().remove(SaleStore.SCHEDULE, sale.toString());
        }
        redis.delete("spotlock:create-sale:" + tenant + ":" + request);
    }

    @Test
    void earlyRanksFollowLotteryScoresAndFreezeAheadOfFifoArrivals() {
        sale = sales.create(tenant, new Sale.Settings(offering, Instant.now().plusSeconds(600), 200, 2), request).id();
        var early = IntStream.range(0, 32).mapToObj(i -> queue.join(sale, "early-" + i)).toList();
        assertThat(early).allMatch(SaleQueue.Position::provisional);
        var keys = SaleStore.keys(sale);
        var draw = redis.opsForZSet().rangeWithScores(keys.get(1), 0, -1);
        assertThat(draw).hasSize(32).allMatch(entry -> entry.getScore() < 0);
        // Cross the opening boundary without relying on sleeps or the speed of CI.
        redis.opsForHash().put(keys.getFirst(), "opens", "0");
        assertThat(queue.join(sale, "after-one").position()).isEqualTo(33);
        assertThat(queue.join(sale, "after-two").position()).isEqualTo(34);
        assertThat(queue.join(sale, "after-one").position()).isEqualTo(33);
        int position = 1;
        for (var entry : draw) {
            UUID visitor = UUID.fromString(entry.getValue());
            assertThat(queue.lookup(sale, visitor)).isEqualTo(new SaleQueue.Position(visitor, position++, false, 0, null, null));
        }
        assertThat(queue.join(sale, "early-0").visitorId()).isEqualTo(early.getFirst().visitorId());
        assertThat(redis.opsForZSet().size(keys.get(1))).isEqualTo(34);
    }

    @Test
    void replicasShareTheRollingBudgetAndRefreshingDoesNotExtendThePass() throws Exception {
        sale = sales.create(tenant, new Sale.Settings(offering, Instant.now().plusSeconds(600), 2, 1), request).id();
        var visitors = IntStream.range(0, 4).mapToObj(i -> queue.join(sale, "guest-" + i).visitorId()).toList();
        assertThat(scheduler.admit(sale)).isZero();
        var keys = SaleStore.keys(sale);
        var first = redis.opsForZSet().range(keys.get(1), 0, 1);
        redis.opsForHash().put(keys.getFirst(), "opens", "0");
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = pool.submit(() -> scheduler.admit(sale));
            var two = pool.submit(() -> scheduler.admit(sale));
            assertThat(one.get() + two.get()).isEqualTo(2);
        }
        assertThat(scheduler.admit(sale)).isZero();
        assertThat(queue.counts(tenant, sale)).isEqualTo(new SaleQueue.Counts(2, 2, 0));
        for (UUID visitor : visitors) {
            var place = queue.lookup(sale, visitor);
            if (first.contains(visitor.toString())) {
                assertThat(place.position()).isZero();
                assertThat(place.admissionToken()).isNotBlank();
                assertThat(queue.lookup(sale, visitor)).isEqualTo(place);

            } else {
                assertThat(place.admissionToken()).isNull();
                assertThat(place.estimatedWaitSeconds()).isPositive();
            }
        }
        first.forEach(visitor -> redis.opsForZSet().add(keys.get(4), visitor, System.currentTimeMillis() - 61000));
        assertThat(scheduler.admit(sale)).isEqualTo(2);
    }

    @Test
    void concurrentRetriesAllocateOneEntryPerKeyAndNoRankGaps() throws Exception {
        sale = sales.create(tenant, new Sale.Settings(offering, Instant.now().minusSeconds(60), 200, 2), request).id();
        int visitors = 24;
        var start = new CyclicBarrier(visitors * 2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var attempts = IntStream.range(0, visitors * 2).mapToObj(i -> pool.submit(() -> {
                start.await(15, TimeUnit.SECONDS);
                return queue.join(sale, "visitor-" + (i % visitors));
            })).toList();
            var ranks = new ArrayList<Long>();
            for (int i = 0; i < visitors; i++) {
                var first = attempts.get(i).get(20, TimeUnit.SECONDS);
                assertThat(attempts.get(i + visitors).get(20, TimeUnit.SECONDS)).isEqualTo(first);
                ranks.add(first.position());
            }
            assertThat(ranks).containsExactlyInAnyOrderElementsOf(LongStream.rangeClosed(1, visitors).boxed().toList());
        }
    }

    @Test
    void onlyTheOwningManagerCanConfigureAndVisitorsCanRecoverTheirPlace() throws Exception {
        login("manager", tenant, "MANAGER");
        login("other", UUID.randomUUID(), "OWNER");
        login("staff", tenant, "STAFF");
        String auth = "Bearer manager";
        String body = json.writeValueAsString(new Sale.Settings(offering, Instant.now().plusSeconds(600), 100, 2));
        mvc.perform(post("/sales").header("Authorization", "Bearer staff")).andExpect(status().isForbidden());
        var response = mvc.perform(post("/sales").header("Authorization", auth).header("Idempotency-Key", request)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse();
        verify(offerings).requireOwned(offering, "manager");
        sale = json.readValue(response.getContentAsString(), Sale.class).id();
        String path = "/sales/" + sale;
        mvc.perform(post("/sales").header("Authorization", auth).header("Idempotency-Key", request)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.id").value(sale.toString()));
        mvc.perform(get(path).header("Authorization", "Bearer other")).andExpect(status().isNotFound());
        mvc.perform(delete(path).header("Authorization", "Bearer other")).andExpect(status().isNotFound());
        String limits = """
                {"admissionRatePerMinute":200,"maxPerPerson":3}
                """;
        mvc.perform(put(path).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(limits))
                .andExpect(status().isOk()).andExpect(jsonPath("$.admissionRatePerMinute").value(200));
        String join = "/public" + path + "/queue";
        mvc.perform(post(join)).andExpect(status().isBadRequest());
        var joined = mvc.perform(post(join).header("Idempotency-Key", "visit"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.position").value(1))
                .andReturn().getResponse();
        var visitor = json.readValue(joined.getContentAsString(), SaleQueue.Position.class).visitorId();
        when(offerings.sold(sale, "staff")).thenReturn(3L);
        mvc.perform(get(path + "/stats").header("Authorization", "Bearer staff"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.waiting").value(1))
                .andExpect(jsonPath("$.sold").value(3)).andExpect(jsonPath("$.blocked").value(0));
        mvc.perform(get(path + "/stats").header("Authorization", "Bearer other"))
                .andExpect(status().isNotFound());
        mvc.perform(get(join + "/" + visitor)).andExpect(jsonPath("$.provisional").value(true));
        mvc.perform(get(join + "/" + UUID.randomUUID())).andExpect(status().isNotFound());
        mvc.perform(put(path).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(limits))
                .andExpect(status().isConflict());
        mvc.perform(delete(path).header("Authorization", auth)).andExpect(status().isNoContent());
        mvc.perform(get(join + "/" + visitor)).andExpect(status().isNotFound());
    }

    private void login(String token, UUID id, String role) {
        when(decoder.decode(token)).thenReturn(Jwt.withTokenValue(token).header("alg", "RS256").subject(token)
                .claim("azp", "spotlock-web").claim("tenant_id", id.toString())
                .claim("realm_access", Map.of("roles", List.of(role))).build());
    }
}
