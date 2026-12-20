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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

import dev.spotlock.booking.adapter.in.messaging.OrderListener;
import dev.spotlock.booking.adapter.out.persistence.HoldLifecycle;
import dev.spotlock.booking.adapter.out.persistence.HoldStore;
import dev.spotlock.booking.adapter.out.persistence.WaitlistStore;
import dev.spotlock.booking.adapter.out.persistence.ScheduleStore;
import dev.spotlock.booking.domain.ScheduleDefinition;
import dev.spotlock.booking.domain.WeeklySchedule;
import dev.spotlock.events.EventEnvelope;
import dev.spotlock.events.OrderConfirmed;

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
class HoldLifecycleIT {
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
    @Autowired ScheduleStore schedules;
    @Autowired HoldLifecycle lifecycle;
    @Autowired OrderListener listener;
    @Autowired TransactionTemplate transactions;
    @Autowired JsonMapper json;

    private final UUID tenant = UUID.randomUUID();
    private UUID slot;
    private HoldLifecycle.Key key;
    private OrderConfirmed order;

    @BeforeEach
    void reserve() {
        String slug = "test-" + tenant;
        slot = SlotFixture.createSlot(jdbc, tenant, slug);
        var hold = holds.reserve(slug, slot, 2, "first");
        key = new HoldLifecycle.Key(tenant, hold.holdId());
        order = new OrderConfirmed(UUID.randomUUID(), hold.holdId(), slot, 2);
    }

    @Test
    void simultaneousDeliveriesSellTheHeldQuantityOnlyOnce() throws Exception {
        var event = new EventEnvelope<>(UUID.randomUUID(), OrderConfirmed.TYPE, 1, Instant.now(),
                tenant, order.orderId().toString(), order);
        var body = json.writeValueAsString(event);
        race(() -> listener.receive(body));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM processed_order_event WHERE tenant_id = ? AND event_id = ?
                """, Integer.class, tenant, event.eventId())).isOne();
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant, order)).isFalse();
        assertThat(lifecycle.expire(key)).isFalse();
        assertCapacity("CONVERTED", 0, 2);
        assertThat(expiryEvents()).isZero();
    }

    @Test
    void concurrentSweepersReleaseOnceAndRejectLateConfirmation() throws Exception {
        assertThat(lifecycle.due()).doesNotContain(key);
        assertThat(lifecycle.expire(key)).isFalse();
        makeDue();
        assertThat(lifecycle.due()).contains(key);
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant, order)).isFalse();
        race(() -> lifecycle.due().forEach(lifecycle::expire));
        assertThat(lifecycle.expire(key)).isFalse();
        assertThat(lifecycle.due()).doesNotContain(key);
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant, order)).isFalse();
        assertCapacity("EXPIRED", 0, 0);
        assertThat(expiryEvents()).isOne();
        assertThat(holds.reserve("test-" + tenant, slot, 4, "after-expiry").quantity()).isEqualTo(4);
    }

    @Test
    void rolledBackExpiryLeavesTheHoldCapacityAndEventTogether() {
        makeDue();
        transactions.executeWithoutResult(tx -> {
            assertThat(lifecycle.expire(key)).isTrue();
            tx.setRollbackOnly();
        });
        assertCapacity("ACTIVE", 2, 0);
        assertThat(expiryEvents()).isZero();
        assertThat(lifecycle.expire(key)).isTrue();
        assertThat(expiryEvents()).isOne();
    }

    @Test
    void rejectsMismatchedTenantSlotAndQuantity() {
        assertThat(lifecycle.convert(UUID.randomUUID(), UUID.randomUUID(), order)).isFalse();
        assertThat(lifecycle.expire(new HoldLifecycle.Key(UUID.randomUUID(), key.holdId()))).isFalse();
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant, new OrderConfirmed(order.orderId(), key.holdId(), slot, 1))).isFalse();
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant,
                new OrderConfirmed(order.orderId(), key.holdId(), UUID.randomUUID(), 2))).isFalse();
        assertCapacity("ACTIVE", 2, 0);
    }

    @Test
    void rollbackDoesNotConsumeTheConfirmation() {
        UUID event = UUID.randomUUID();
        transactions.executeWithoutResult(tx -> {
            assertThat(lifecycle.convert(event, tenant, order)).isTrue();
            tx.setRollbackOnly();
        });
        assertCapacity("ACTIVE", 2, 0);
        assertThat(lifecycle.convert(event, tenant, order)).isTrue();
        assertCapacity("CONVERTED", 0, 2);
    }

    @Test
    void removingASlotPreservesItsExpiredHoldHistory() {
        makeDue();
        assertThat(lifecycle.expire(key)).isTrue();
        UUID offering = jdbc.queryForObject("SELECT offering_id FROM slot WHERE tenant_id = ? AND id = ?",
                UUID.class, tenant, slot);
        var next = LocalDate.now(ZoneId.of("Asia/Colombo")).plusDays(5);
        var schedule = new WeeklySchedule(next, next, 1, Map.of(next.getDayOfWeek(), Set.of(LocalTime.NOON)));
        assertThat(schedules.replace(tenant, offering, new ScheduleDefinition(schedule, Set.of(), Map.of()),
                Instant.now())).isTrue();
        assertCapacity("EXPIRED", 0, 0);
        assertThat(jdbc.queryForObject("SELECT status FROM slot WHERE tenant_id = ? AND id = ?",
                String.class, tenant, slot)).isEqualTo("CANCELLED");
    }

    @Test
    void repeatedOrderFailureReleasesActiveHoldOnlyOnce() throws Exception {
        var event = new EventEnvelope<>(UUID.randomUUID(), "order.failed", 1, Instant.now(),
                tenant, order.orderId().toString(), order);
        String body = json.writeValueAsString(event);
        race(() -> listener.receive(body));
        assertCapacity("RELEASED", 0, 0);
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant, order)).isFalse();
        assertThat(lifecycle.expire(key)).isFalse();
        assertThat(expiryEvents()).isZero();
    }

    @Test
    void lateFailureCannotUndoACompletedSale() {
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant, order)).isTrue();
        assertThat(lifecycle.release(UUID.randomUUID(), tenant, order)).isFalse();
        assertCapacity("CONVERTED", 0, 2);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM booking_outbox WHERE tenant_id = ? AND body->>'type' = 'hold.converted'
                """, Integer.class, tenant)).isOne();
    }

    @Test
    void replayedCancellationOnlyReleasesTheMatchingSaleOnce() throws Exception {
        assertThat(lifecycle.cancelSale(tenant, order)).isFalse();
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant, order)).isTrue();
        assertThat(lifecycle.cancelSale(UUID.randomUUID(), order)).isFalse();
        assertThat(lifecycle.cancelSale(tenant, new OrderConfirmed(order.orderId(), key.holdId(), slot, 1))).isFalse();
        assertCapacity("CONVERTED", 0, 2);
        var event = new EventEnvelope<>(UUID.randomUUID(), "order.cancelled", 1, Instant.now(),
                tenant, order.orderId().toString(), order);
        var message = json.writeValueAsString(event);
        race(() -> listener.receive(message));
        assertThat(lifecycle.cancelSale(tenant, order)).isFalse();
        assertCapacity("RELEASED", 0, 0);
    }

    @Test
    void cancelledSaleIsRefilledExactlyOnceByWaitlistedGuest() throws Exception {
        String slug = "test-" + tenant;
        holds.reserve(slug, slot, 2, "other");
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant, order)).isTrue();
        waitlist.join(slug, slot, 2, "next@example.com", "next");
        var cancellation = json.writeValueAsString(new EventEnvelope<>(UUID.randomUUID(), "order.cancelled",
                1, Instant.now(), tenant, order.orderId().toString(), order));
        race(() -> listener.receive(cancellation));
        assertCapacity("RELEASED", 4, 0);
        var offer = invitation("next@example.com");
        var accepted = waitlist.accept(slug, offer.id(), offer.token());
        var replacement = new OrderConfirmed(UUID.randomUUID(), accepted.holdId(), slot, 2);
        var confirmation = json.writeValueAsString(new EventEnvelope<>(UUID.randomUUID(), OrderConfirmed.TYPE,
                1, Instant.now(), tenant, replacement.orderId().toString(), replacement));
        race(() -> listener.receive(confirmation));
        listener.receive(cancellation);
        assertCapacity("RELEASED", 2, 2);
        assertThat(jdbc.queryForObject("SELECT status FROM booking_hold WHERE tenant_id = ? AND id = ?",
                String.class, tenant, accepted.holdId())).isEqualTo("CONVERTED");
    }

    @Test
    void expiredOfferPassesToNextEligibleGroupWithoutOverselling() throws Exception {
        String slug = "test-" + tenant;
        assertThatThrownBy(() -> waitlist.join(slug, slot, 1, "early@example.com", "early")).hasMessageContaining("409");
        holds.reserve(slug, slot, 2, "fill");
        waitlist.join(slug, slot, 3, "large@example.com", "large");
        race(() -> waitlist.join(slug, slot, 2, "first@example.com", "join"));
        waitlist.join(slug, slot, 2, "FIRST@example.com", "duplicate");
        assertThatThrownBy(() -> waitlist.join(slug, slot, 1, "other@example.com", "join")).hasMessageContaining("409");
        waitlist.join(slug, slot, 1, "second@example.com", "second");
        waitlist.join(slug, slot, 1, "third@example.com", "third");
        assertThat(lifecycle.convert(UUID.randomUUID(), tenant, order)).isTrue();
        race(() -> lifecycle.cancelSale(tenant, order));
        assertCapacity("RELEASED", 4, 0);
        assertThatThrownBy(() -> holds.reserve(slug, slot, 1, "compete")).isInstanceOf(HoldStore.Rejected.class);

        var first = invitation("first@example.com");
        var preview = waitlist.preview(slug, first.id(), first.token());
        assertThat(preview.expiresAt()).isBetween(Instant.now().plusSeconds(7100), Instant.now().plusSeconds(7201));
        assertThatThrownBy(() -> waitlist.accept(slug, first.id(), UUID.randomUUID())).hasMessageContaining("404");
        assertThatThrownBy(() -> waitlist.accept("other-" + slug, first.id(), first.token())).hasMessageContaining("404");
        jdbc.update("UPDATE waitlist_entry SET expires_at = clock_timestamp() WHERE tenant_id = ? AND id = ?",
                tenant, first.id());
        assertThatThrownBy(() -> waitlist.accept(slug, first.id(), first.token())).hasMessageContaining("410");
        var due = new WaitlistStore.Key(tenant, first.id());
        assertThat(waitlist.due()).contains(due);
        race(() -> waitlist.expire(due));
        assertThat(waitlist.due()).doesNotContain(due);
        assertCapacity("RELEASED", 4, 0);

        var second = invitation("second@example.com");
        var third = invitation("third@example.com");
        assertThat(waitlist.preview(slug, third.id(), third.token()).accepted()).isFalse();
        race(() -> waitlist.accept(slug, second.id(), second.token()));
        var hold = waitlist.accept(slug, second.id(), second.token());
        assertThat(hold.quantity()).isOne();
        assertThat(hold.expiresAt()).isBetween(Instant.now(), Instant.now().plusSeconds(481));
        assertThat(waitlist.accept(slug, second.id(), second.token())).isEqualTo(hold);
        assertCapacity("RELEASED", 4, 0);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_hold WHERE tenant_id = ?", Integer.class, tenant))
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM booking_outbox WHERE tenant_id = ? AND topic = 'booking.waitlist'
                    AND body->>'type' = 'waitlist.offer-created'
                """, Integer.class, tenant)).isEqualTo(3);
    }

    @Test
    void expiredHoldsOfferCapacityAndAcceptedHoldExpiryRefillsAgain() {
        String slug = "test-" + tenant;
        holds.reserve(slug, slot, 2, "fill");
        waitlist.join(slug, slot, 2, "a@example.com", "a");
        waitlist.join(slug, slot, 2, "b@example.com", "b");
        makeDue();
        assertThat(lifecycle.expire(key)).isTrue();
        var offer = invitation("a@example.com");
        var hold = waitlist.accept(slug, offer.id(), offer.token());
        jdbc.update("UPDATE booking_hold SET expires_at = clock_timestamp() WHERE tenant_id = ? AND id = ?",
                tenant, hold.holdId());
        assertThat(lifecycle.expire(new HoldLifecycle.Key(tenant, hold.holdId()))).isTrue();
        assertThat(invitation("b@example.com").id()).isNotEqualTo(offer.id());
        assertCapacity("EXPIRED", 4, 0);
    }

    @Test
    void publicWaitlistValidatesJoinAndRequiresTheRightOfferToken() throws Exception {
        String slug = "test-" + tenant;
        holds.reserve(slug, slot, 2, "fill");
        String join = "/public/" + slug + "/waitlist";
        var body = json.writeValueAsString(Map.of("slotId", slot, "quantity", 2, "email", "guest@example.com"));
        mvc.perform(post(join).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        mvc.perform(post(join).header("Idempotency-Key", "join").contentType(MediaType.APPLICATION_JSON)
                .content(body.replace("guest@example.com", "invalid"))).andExpect(status().isBadRequest());
        mvc.perform(post(join).header("Idempotency-Key", "join").contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isAccepted());
        assertThat(lifecycle.release(UUID.randomUUID(), tenant, order)).isTrue();
        var offer = invitation("guest@example.com");
        String secret = "local-notification-test-key-32-bytes";
        String internal = "/internal/notifications/" + tenant;
        String pending = internal + "/offers/" + offer.id();
        mvc.perform(get(pending)).andExpect(status().isForbidden());
        mvc.perform(get(internal + "/sessions/" + slot).header("X-Notification-Key", secret))
                .andExpect(status().isOk()).andExpect(jsonPath("$.business").value("Demo"))
                .andExpect(jsonPath("$.zone").value("Asia/Colombo"));
        mvc.perform(get(pending.replace(tenant.toString(), UUID.randomUUID().toString())).header("X-Notification-Key", secret))
                .andExpect(status().isNoContent());
        mvc.perform(get(pending).header("X-Notification-Key", secret)).andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("guest@example.com"))
                .andExpect(jsonPath("$.token").value(offer.token().toString()));
        mvc.perform(post(pending).header("X-Notification-Key", secret)).andExpect(status().isNoContent());
        mvc.perform(get(pending).header("X-Notification-Key", secret)).andExpect(status().isNoContent());
        String url = "/public/waitlist-offers/" + offer.id();
        mvc.perform(get(url).param("tenantSlug", slug).header("X-Offer-Token", offer.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.quantity").value(2))
                .andExpect(jsonPath("$.accepted").value(false)).andExpect(jsonPath("$.email").doesNotExist());
        mvc.perform(post(url + "/accept").param("tenantSlug", slug).header("X-Offer-Token", UUID.randomUUID())
                .header("Idempotency-Key", "claim")).andExpect(status().isNotFound());
        mvc.perform(post(url + "/accept").param("tenantSlug", slug).header("X-Offer-Token", offer.token())
                .header("Idempotency-Key", "claim")).andExpect(status().isOk())
                .andExpect(jsonPath("$.holdId").isNotEmpty()).andExpect(jsonPath("$.quantity").value(2));
        assertCapacity("RELEASED", 4, 0);
    }

    private Invitation invitation(String email) {
        return jdbc.queryForObject("""
                SELECT body->'payload'->>'offerId', body->'payload'->>'token' FROM booking_outbox
                WHERE tenant_id = ? AND body->>'type' = 'waitlist.offer-created' AND body->'payload'->>'email' = ?
                """, (rs, i) -> new Invitation(UUID.fromString(rs.getString(1)), UUID.fromString(rs.getString(2))),
                tenant, email);
    }

    private record Invitation(UUID id, UUID token) {}

    private void makeDue() {
        jdbc.update("UPDATE booking_hold SET expires_at = clock_timestamp() WHERE tenant_id = ? AND id = ?",
                tenant, key.holdId());
    }

    private void assertCapacity(String status, int held, int sold) {
        assertThat(jdbc.queryForMap("""
                SELECT h.status, s.held, s.sold FROM booking_hold h
                JOIN slot s ON s.tenant_id = h.tenant_id AND s.id = h.slot_id
                WHERE h.tenant_id = ? AND h.id = ?
                """, tenant, key.holdId())).containsEntry("status", status)
                .containsEntry("held", held).containsEntry("sold", sold);
    }

    private int expiryEvents() {
        return jdbc.queryForObject("""
                SELECT count(*) FROM booking_outbox WHERE tenant_id = ? AND message_key = ?
                    AND topic = 'booking.holds' AND body->>'type' = 'hold.expired'
                    AND body->'payload'->>'holdId' = ?
                """, Integer.class, tenant, slot.toString(), key.holdId().toString());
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
