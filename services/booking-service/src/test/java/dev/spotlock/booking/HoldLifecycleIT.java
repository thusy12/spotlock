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
import org.springframework.jdbc.core.JdbcTemplate;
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
import dev.spotlock.booking.adapter.out.persistence.ScheduleStore;
import dev.spotlock.booking.domain.ScheduleDefinition;
import dev.spotlock.booking.domain.WeeklySchedule;
import dev.spotlock.events.EventEnvelope;
import dev.spotlock.events.OrderConfirmed;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {"spotlock.outbox.enabled=false", "spring.kafka.listener.auto-startup=false",
        "spotlock.holds.expiry-initial-delay=PT1H"})
@Testcontainers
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
    @Autowired HoldStore holds;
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
