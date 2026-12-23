package dev.spotlock.booking.adapter.out.messaging;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name = "spotlock.outbox.enabled", matchIfMissing = true)
public class OutboxPublisher {
    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, String> kafka;

    OutboxPublisher(JdbcTemplate jdbc, KafkaTemplate<String, String> kafka) {
        this.jdbc = jdbc;
        this.kafka = kafka;
    }

    @Transactional
    public int publishPending() {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_publisher");
        var entries = jdbc.query("""
                SELECT id, topic, message_key, body FROM booking_outbox
                WHERE published_at IS NULL ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new PendingEvent(row.getLong("id"), row.getString("topic"),
                row.getString("message_key"), row.getString("body")));

        // Send the batch in order, then wait. The idempotent producer keeps that order within a partition.
        // Any failure rolls back the whole batch, so its events are sent again.
        var sends = entries.stream()
                .map(event -> kafka.send(event.topic(), event.key(), event.body())).toList();
        for (int i = 0; i < sends.size(); i++) {
            confirm(entries.get(i), sends.get(i));
        }
        jdbc.batchUpdate("UPDATE booking_outbox SET published_at = clock_timestamp() WHERE id = ?",
                entries.stream().map(event -> new Object[] {event.id()}).toList());
        return entries.size();
    }

    private static void confirm(PendingEvent event, Future<?> send) {
        try {
            send.get(6, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while sending outbox event " + event.id(), exception);
        } catch (ExecutionException | TimeoutException exception) {
            throw new IllegalStateException("Could not send outbox event " + event.id(), exception);
        }
    }

    private record PendingEvent(long id, String topic, String key, String body) {}
}
