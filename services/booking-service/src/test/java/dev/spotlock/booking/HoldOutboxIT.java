package dev.spotlock.booking;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

import dev.spotlock.booking.adapter.out.messaging.OutboxPublisher;
import dev.spotlock.booking.adapter.out.persistence.HoldStore;
import dev.spotlock.booking.adapter.out.persistence.PublicAvailabilityStore;
import dev.spotlock.events.EventEnvelope;
import dev.spotlock.events.HoldCreated;
import dev.spotlock.events.OrderConfirmed;

import static org.awaitility.Awaitility.await;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@DirtiesContext
@SpringBootTest(properties = {"spotlock.outbox.initial-delay=PT1H", "spring.kafka.listener.auto-startup=false"})
class HoldOutboxIT {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.2").withStartupAttempts(2);

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;
    @Autowired private HoldStore holds;
    @Autowired private PublicAvailabilityStore availability;
    @Autowired private OutboxPublisher publisher;
    @Autowired private JsonMapper json;
    @Autowired private KafkaTemplate<String, String> kafka;
    @Autowired private KafkaListenerEndpointRegistry listeners;
    @MockitoBean private JwtDecoder decoder;

    @Test
    void publishesCommittedHoldOnceOnRetryAndRollsBackTheHoldAndEventTogether() throws Exception {
        // Separate cold broker startup from the time budget for processing an order.
        var orders = listeners.getListenerContainers().stream()
                .filter(container -> "booking-order-confirmations".equals(container.getGroupId()))
                .findFirst().orElseThrow();
        orders.start();
        await().alias("booking consumer assigned orders partition").atMost(Duration.ofMinutes(1))
                .untilAsserted(() -> assertThat(orders.getAssignedPartitions())
                        .contains(new TopicPartition(OrderConfirmed.TOPIC, 0)));

        UUID tenantId = UUID.randomUUID();
        UUID slotId = SlotFixture.createSlot(jdbc, tenantId, "outbox-demo");
        transactions.executeWithoutResult(transaction -> {
            holds.reserve("outbox-demo", slotId, 2, "rolled-back");
            transaction.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_hold", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_outbox", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT held FROM slot WHERE id = ?", Integer.class, slotId)).isZero();
        assertThat(publisher.publishPending()).isZero();

        var hold = holds.reserve("outbox-demo", slotId, 2, "committed");
        assertThat(holds.reserve("outbox-demo", slotId, 2, "committed")).isEqualTo(hold);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_outbox WHERE published_at IS NULL", Long.class))
                .isEqualTo(1L);
        assertThat(publisher.publishPending()).isEqualTo(1);
        assertThat(publisher.publishPending()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_outbox WHERE published_at IS NOT NULL", Long.class))
                .isEqualTo(1L);

        var partition = new TopicPartition(HoldCreated.TOPIC, 0);
        try (var consumer = new KafkaConsumer<String, String>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false), new StringDeserializer(), new StringDeserializer())) {
            consumer.assign(List.of(partition));
            consumer.seekToBeginning(List.of(partition));
            assertThat(consumer.endOffsets(List.of(partition), Duration.ofSeconds(10))).containsEntry(partition, 1L);
            var records = consumer.poll(Duration.ofSeconds(10));
            assertThat(records.count()).isEqualTo(1);
            var record = records.iterator().next();
            assertThat(record.key()).isEqualTo(slotId.toString());
            var event = json.readTree(record.value());
            assertThat(event.path("type").asString()).isEqualTo(HoldCreated.TYPE);
            assertThat(event.path("version").asInt()).isEqualTo(HoldCreated.VERSION);
            assertThat(event.path("tenantId").asString()).isEqualTo(tenantId.toString());
            assertThat(event.path("payload").path("holdId").asString()).isEqualTo(hold.holdId().toString());
            assertThat(event.path("payload").path("quantity").asInt()).isEqualTo(2);
        }

        var payload = new OrderConfirmed(UUID.randomUUID(), hold.holdId(), slotId, hold.quantity());
        String key = payload.orderId().toString();
        String message = json.writeValueAsString(new EventEnvelope<>(UUID.randomUUID(), OrderConfirmed.TYPE,
                OrderConfirmed.VERSION, Instant.now(), tenantId, key, payload));
        kafka.send(OrderConfirmed.TOPIC, key, message).get(10, java.util.concurrent.TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(jdbc.queryForMap("SELECT held, sold FROM slot WHERE tenant_id = ? AND id = ?",
                        tenantId, slotId)).containsEntry("held", 0).containsEntry("sold", 2));

        var expiring = holds.reserve("outbox-demo", slotId, 2, "expires");
        var offering = jdbc.queryForObject("SELECT offering_id FROM slot WHERE tenant_id = ? AND id = ?",
                UUID.class, tenantId, slotId);
        var now = Instant.now();
        assertThat(remaining(offering, now)).isZero();
        jdbc.update("UPDATE booking_hold SET expires_at = clock_timestamp() WHERE tenant_id = ? AND id = ?",
                tenantId, expiring.holdId());
        await().pollInterval(Duration.ofMillis(50)).atMost(Duration.ofSeconds(2))
                .untilAsserted(() -> assertThat(remaining(offering, now)).isEqualTo(2));
    }

    private int remaining(UUID offering, Instant now) {
        return availability.availability("outbox-demo", offering, now, now.plus(Duration.ofDays(2)), now)
                .orElseThrow().slots().getFirst().remainingCapacity();
    }
}
