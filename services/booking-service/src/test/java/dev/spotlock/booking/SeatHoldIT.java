package dev.spotlock.booking;

import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.spotlock.booking.adapter.out.persistence.CheckoutHoldStore;
import dev.spotlock.booking.adapter.out.persistence.HoldLifecycle;
import dev.spotlock.booking.adapter.out.persistence.HoldStore;
import dev.spotlock.events.OrderConfirmed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"spotlock.outbox.enabled=false", "spring.kafka.listener.auto-startup=false",
        "spotlock.holds.expiry-initial-delay=PT1H"})
@Testcontainers
@AutoConfigureMockMvc
class SeatHoldIT {
    private static final String SECRET = UUID.randomUUID().toString();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("SPOTLOCK_ADMISSION_SECRET", () -> SECRET);
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.data.redis.host", REDIS::getHost);
        properties.add("spring.data.redis.port", REDIS::getFirstMappedPort);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private dev.spotlock.booking.adapter.out.persistence.OfferingStore offerings;
    @Autowired private HoldStore holds;
    @Autowired private HoldLifecycle lifecycle;
    @Autowired private CheckoutHoldStore checkout;
    @Autowired private StringRedisTemplate redis;

    private final UUID tenant = UUID.randomUUID();
    private final String slug = "hall-" + tenant;
    private UUID slot;
    private String key;

    @BeforeEach
    void setup() {
        slot = SlotFixture.createSlot(jdbc, tenant, slug);
        key = "spotlock:seat:" + tenant + ":" + slot + ":A1";
        jdbc.update("""
                UPDATE offering SET type = 'SEATED_EVENT',
                    price_tiers = '[{"name":"Floor","price":{"amount":50,"currency":"USD"}},
                                    {"name":"Rear","price":{"amount":20,"currency":"USD"}}]',
                    seat_map = '[{"id":"A1","zone":"Floor"},{"id":"A2","zone":"Floor"},
                                 {"id":"B1","zone":"Rear"},{"id":"B2","zone":"Rear"}]'
                WHERE tenant_id = ?
                """, tenant);
    }

    @Test
    void oneWinnerEvenAfterRedisKeyLossAndDuplicateConfirmation() throws Exception {
        mvc.perform(get("/public/other/slots/" + slot + "/seats")).andExpect(status().isNotFound());
        checkSeat("AVAILABLE");
        int guests = 24;
        var ready = new CyclicBarrier(guests);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var attempts = IntStream.range(0, guests).mapToObj(i -> pool.submit(() -> {
                ready.await(15, TimeUnit.SECONDS);
                return request("guest-" + i, "\"seatIds\":[\"A1\"]");
            })).toList();
            int winners = 0;
            for (var attempt : attempts) {
                int status = attempt.get(30, TimeUnit.SECONDS);
                assertThat(status).isIn(201, 409);
                if (status == 201) {
                    winners++;
                }
            }
            assertThat(winners).isOne();
        }
        String winner = jdbc.queryForObject("SELECT idempotency_key FROM booking_hold WHERE tenant_id = ?", String.class, tenant);
        var hold = holds.reserveSeat(slug, slot, "A1", winner);
        assertThat(hold.seatIds()).containsExactly("A1");
        assertThat(redis.opsForValue().get(key)).isEqualTo(hold.holdId().toString());
        assertThat(redis.getExpire(key)).isBetween(1L, 480L);
        assertThat(checkout.findActive(hold.holdId()).orElseThrow().priceTiers())
                .extracting(tier -> tier.name()).containsExactly("Floor");
        assertThat(request(winner, "\"seatIds\":[\"B1\"]")).isEqualTo(409);
        checkSeat("HELD");
        redis.delete(key);
        assertThat(request("lost", "\"seatIds\":[\"A1\"]")).isEqualTo(409);
        assertThat(redis.hasKey(key)).isFalse();
        var order = new OrderConfirmed(UUID.randomUUID(), hold.holdId(), slot, 1);
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant, order)).isTrue();
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant, order)).isFalse();
        assertThat(request("sold", "\"seatIds\":[\"A1\"]")).isEqualTo(409);
        assertThat(jdbc.queryForMap("SELECT held, sold FROM slot WHERE id = ?", slot))
                .containsEntry("held", 0).containsEntry("sold", 1);
        checkSeat("SOLD");
        assertThat(lifecycle.cancelSale(tenant, order)).isTrue();
        checkSeat("AVAILABLE");
        var replacement = holds.reserveSeat(slug, slot, "A1", "new");
        assertThat(lifecycle.release(UUID.randomUUID(), tenant,
                new OrderConfirmed(UUID.randomUUID(), replacement.holdId(), slot, 1))).isTrue();
        assertThat(redis.hasKey(key)).isFalse();
        checkSeat("AVAILABLE");
        assertThat(jdbc.queryForList("""
                SELECT body->'payload'->>'state' FROM booking_outbox
                WHERE tenant_id = ? AND body->>'type' = 'seat.state-changed' ORDER BY id
                """, String.class, tenant)).containsExactly("HELD", "SOLD", "AVAILABLE", "HELD", "AVAILABLE");
    }

    @Test
    void expiryFreesTheSeatAndMixedRequestsAreRejected() throws Exception {
        assertThat(request("quantity", "\"quantity\":1")).isEqualTo(409);
        assertThat(request("both", "\"quantity\":1,\"seatIds\":[\"A1\"]")).isEqualTo(400);
        assertThat(request("missing", "\"seatIds\":[\"C1\"]")).isEqualTo(404);
        var hold = holds.reserveSeat(slug, slot, "A1", "first");
        jdbc.update("UPDATE booking_hold SET expires_at = clock_timestamp() WHERE id = ?", hold.holdId());
        assertThat(lifecycle.expire(new HoldLifecycle.Key(tenant, hold.holdId()))).isTrue();
        assertThat(redis.hasKey(key)).isFalse();
        checkSeat("AVAILABLE");
        var next = holds.reserveSeat(slug, slot, "A1", "next");
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant,
                new OrderConfirmed(UUID.randomUUID(), next.holdId(), slot, 1))).isTrue();
        assertThat(redis.hasKey(key)).isFalse();
    }

    @Test
    void saleCannotBeBypassedWithTheNormalHoldPathOrReusedForAnotherSeat() throws Exception {
        UUID sale = UUID.randomUUID();
        UUID offering = jdbc.queryForObject("""
                UPDATE offering SET sale_id = ?, sale_ends_at = now() + interval '1 hour'
                WHERE tenant_id = ? RETURNING id
                """, UUID.class, sale, tenant);
        assertThat(request("missing", "\"seatIds\":[\"A1\"]")).isEqualTo(403);
        var claims = new com.nimbusds.jwt.JWTClaimsSet.Builder().issuer("https://waiting-room.spotlock.invalid")
                .subject(UUID.randomUUID().toString()).audience("spotlock-holds").claim("sale", sale.toString())
                .claim("tenant", tenant.toString()).claim("offering", offering.toString()).claim("limit", 1)
                .expirationTime(java.util.Date.from(java.time.Instant.now().plusSeconds(60))).build();
        var jwt = new com.nimbusds.jwt.SignedJWT(new com.nimbusds.jose.JWSHeader(com.nimbusds.jose.JWSAlgorithm.HS256), claims);
        jwt.sign(new com.nimbusds.jose.crypto.MACSigner(SECRET));
        String pass = jwt.serialize();
        assertThat(reserve(sale, pass, "first", "A1")).isEqualTo(201);
        assertThat(reserve(sale, pass, "first", "A1")).isEqualTo(201);
        assertThat(reserve(sale, pass, "second", "B1")).isEqualTo(409);
        assertThat(reserve(UUID.randomUUID(), pass, "wrong", "B1")).isEqualTo(403);
        assertThat(jdbc.queryForObject("SELECT held FROM slot WHERE id = ?", Integer.class, slot)).isOne();
        UUID holdId = jdbc.queryForObject("SELECT id FROM booking_hold WHERE tenant_id = ?", UUID.class, tenant);
        var order = new OrderConfirmed(UUID.randomUUID(), holdId, slot, 1);
        assertThat(offerings.soldForSale(tenant, sale)).isZero();
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant, order)).isTrue();
        assertThat(offerings.soldForSale(tenant, sale)).isOne();
        assertThat(offerings.soldForSale(UUID.randomUUID(), sale)).isZero();
        assertThat(lifecycle.cancelSale(tenant, order)).isTrue();
        assertThat(offerings.soldForSale(tenant, sale)).isZero();
    }

    private int reserve(UUID sale, String pass, String attempt, String seat) throws Exception {
        return mvc.perform(post("/public/" + slug + "/sales/" + sale + "/holds")
                        .header("Idempotency-Key", attempt).header("X-Admission-Token", pass)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"slotId\":\"" + slot + "\",\"seatIds\":[\"" + seat + "\"]}"))
                .andReturn().getResponse().getStatus();
    }

    private void checkSeat(String state) throws Exception {
        mvc.perform(get("/public/" + slug + "/slots/" + slot + "/seats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.seats[0].id").value("A1"))
                .andExpect(jsonPath("$.seats[0].state").value(state))
                .andExpect(jsonPath("$.seats[0].holdId").doesNotExist());
    }

    private int request(String idempotencyKey, String selection) throws Exception {
        return mvc.perform(post("/public/" + slug + "/holds").header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"slotId\":\"" + slot + "\"," + selection + "}"))
                .andReturn().getResponse().getStatus();
    }
}
