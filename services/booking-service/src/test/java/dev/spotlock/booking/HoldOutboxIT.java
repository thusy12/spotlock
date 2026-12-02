package dev.spotlock.booking;

import java.time.Duration;
import java.time.OffsetDateTime;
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
import org.springframework.security.oauth2.jwt.JwtDecoder;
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
import dev.spotlock.events.HoldCreated;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "spotlock.outbox.initial-delay=PT1H")
@Testcontainers
class HoldOutboxIT {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.2");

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
    @Autowired private OutboxPublisher publisher;
    @Autowired private JsonMapper json;
    @MockitoBean private JwtDecoder decoder;

    @Test
    void publishesCommittedHoldOnceOnRetryAndRollsBackTheHoldAndEventTogether() {
        UUID tenantId = UUID.randomUUID();
        UUID slotId = createSlot(tenantId);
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
    }

    private UUID createSlot(UUID tenant) {
        UUID venue = UUID.randomUUID();
        UUID offering = UUID.randomUUID();
        UUID slot = UUID.randomUUID();
        OffsetDateTime start = OffsetDateTime.now().plusDays(1);
        jdbc.update("""
                INSERT INTO tenant (id, slug, name, country, currency, time_zone)
                VALUES (?, 'outbox-demo', 'Demo', 'LK', 'LKR', 'Asia/Colombo')
                """, tenant);
        jdbc.update("""
                INSERT INTO venue (tenant_id, id, name, address, time_zone)
                VALUES (?, ?, 'Studio', '1 Main Street', 'Asia/Colombo')
                """, tenant, venue);
        jdbc.update("""
                INSERT INTO offering (tenant_id, id, venue_id, type, name, duration_minutes,
                    capacity, max_per_order, status, price_tiers)
                VALUES (?, ?, ?, 'CLASS', 'Pottery', 60, 4, 4, 'PUBLISHED', '[]'::jsonb)
                """, tenant, offering, venue);
        jdbc.update("""
                INSERT INTO slot (tenant_id, id, offering_id, starts_at, ends_at, capacity, status)
                VALUES (?, ?, ?, ?, ?, 4, 'OPEN')
                """, tenant, slot, offering, start, start.plusHours(1));
        return slot;
    }
}
