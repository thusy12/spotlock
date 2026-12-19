package dev.spotlock.order.messaging;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import dev.spotlock.events.OrderConfirmed;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "spotlock.outbox.enabled", matchIfMissing = true)
public class OrderPublisher {
    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, String> kafka;

    OrderPublisher(JdbcTemplate jdbc, KafkaTemplate<String, String> kafka) {
        this.jdbc = jdbc;
        this.kafka = kafka;
    }

    @Bean
    NewTopic ticketsTopic() {
        return TopicBuilder.name("tickets").partitions(1).replicas(1).build();
    }

    @Bean
    NewTopic ordersTopic() {
        return TopicBuilder.name(OrderConfirmed.TOPIC).partitions(1).replicas(1).build();
    }

    @Scheduled(fixedDelayString = "${spotlock.outbox.poll-delay:PT0.2S}",
               initialDelayString = "${spotlock.outbox.initial-delay:PT0.2S}")
    @Transactional
    public void publishPending() {
        jdbc.execute("SET LOCAL ROLE spotlock_order_publisher");
        var pending = jdbc.query("""
                SELECT id, topic, message_key, body FROM order_outbox
                WHERE published_at IS NULL ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new Pending(row.getLong(1), row.getString(2), row.getString(3), row.getString(4)));
        for (var event : pending) {
            try {
                kafka.send(event.topic(), event.key(), event.body()).get(6, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted publishing order event", ex);
            } catch (ExecutionException | TimeoutException ex) {
                throw new IllegalStateException("Failed to publish order event " + event.id(), ex);
            }
            jdbc.update("UPDATE order_outbox SET published_at = clock_timestamp() WHERE id = ?", event.id());
        }
    }

    private record Pending(long id, String topic, String key, String body) {}
}
