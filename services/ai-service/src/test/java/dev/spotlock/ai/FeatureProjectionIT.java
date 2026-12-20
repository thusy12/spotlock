package dev.spotlock.ai;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import dev.spotlock.events.EventEnvelope;
import dev.spotlock.events.HoldCreated;
import dev.spotlock.events.OrderConfirmed;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Testcontainers
@SpringBootTest
class FeatureProjectionIT {
    @Container static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");
    @Container static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.2").withStartupAttempts(2);

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired FeatureListener listener;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired JsonMapper json;
    @Autowired KafkaTemplate<String, String> kafka;

    private final UUID tenant = UUID.randomUUID();
    private final UUID slot = UUID.randomUUID();
    private final UUID hold = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private final Instant now = Instant.parse("2027-01-04T10:00:00Z");
    private final OrderConfirmed sale = new OrderConfirmed(order, hold, slot, 2,
            now.plusSeconds(3600), now.plusSeconds(7200));

    @Test
    void consumesLiveBookingAndOrderTopics() throws Exception {
        var created = message("hold.created", now.minusSeconds(120),
                new HoldCreated(hold, slot, 2, List.of(), now.plusSeconds(360)));
        kafka.send("booking.holds", slot.toString(), created).get(30, TimeUnit.SECONDS);
        kafka.send("orders", order.toString(), message("order.confirmed", now, sale)).get(30, TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(rows(tenant)).singleElement().satisfies(row -> {
                    assertThat(row).containsEntry("quantity", 2);
                    assertThat((java.math.BigDecimal) row.get("checkout_seconds")).isEqualByComparingTo("120");
                    assertThat((java.math.BigDecimal) row.get("lead_seconds")).isEqualByComparingTo("3600");
                }));
    }

    @Test
    void replayAndLateEventsPreserveOutcomesAndTenantIsolation() {
        var confirmed = message("order.confirmed", now, sale);
        listener.receive("orders", message("order.cancelled", now.plusSeconds(60), sale));
        listener.receive("booking.holds", message("hold.converted", now.plusSeconds(1), sale));
        listener.receive("orders", confirmed);
        listener.receive("orders", confirmed);
        assertThat(rows(tenant)).singleElement().satisfies(row -> assertThat(row)
                .containsEntry("converted", true).containsEntry("cancelled", true)
                .containsEntry("checkout_seconds", null).containsEntry("checked_in", 0L));
        var other = UUID.randomUUID();
        assertThat(rows(other)).isEmpty();
        listener.receive("orders", confirmed.replace(tenant.toString(), other.toString()));
        assertThat(rows(other)).singleElement().satisfies(row -> assertThat(row)
                .containsEntry("cancelled", false).containsEntry("converted", false));
    }

    @Test
    void lateHoldAndRepeatedScanUpdateOnlyTheMatchingBooking() {
        listener.receive("orders", message("order.confirmed", now, sale));
        listener.receive("booking.holds", message("hold.created", now.minusSeconds(80),
                new HoldCreated(hold, slot, 2, List.of(), now.plusSeconds(400))));
        var ticket = Map.of("orderId", order, "slotId", slot, "ticketId", UUID.randomUUID(), "result", "VALID");
        listener.receive("tickets", message("ticket.checked-in", now.plusSeconds(3601), ticket));
        listener.receive("tickets", message("ticket.checked-in", now.plusSeconds(3602), ticket));
        assertThat(rows(tenant)).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("order_id", order).containsEntry("checked_in", 1L);
            assertThat((java.math.BigDecimal) row.get("checkout_seconds")).isEqualByComparingTo("80");
            assertThat((java.math.BigDecimal) row.get("lead_seconds")).isEqualByComparingTo("3600");
        });
    }

    private List<Map<String, Object>> rows(UUID scope) {
        return transactions.execute(status -> {
            jdbc.execute("SET LOCAL ROLE spotlock_ai_runtime");
            jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, scope.toString());
            // Deliberately omit tenant_id here to exercise RLS on the view.
            return jdbc.queryForList("SELECT * FROM booking_features WHERE order_id = ?", order);
        });
    }

    private String message(String type, Instant time, Object payload) {
        return json.writeValueAsString(new EventEnvelope<>(UUID.randomUUID(), type, 1, time,
                tenant, order.toString(), payload));
    }
}
