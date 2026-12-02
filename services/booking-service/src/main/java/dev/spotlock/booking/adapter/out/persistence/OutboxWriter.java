package dev.spotlock.booking.adapter.out.persistence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import dev.spotlock.events.EventEnvelope;

@Repository
class OutboxWriter {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    OutboxWriter(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(String topic, String key, EventEnvelope<?> event) {
        jdbc.update("""
                INSERT INTO booking_outbox (event_id, tenant_id, topic, message_key, body)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb))
                """, event.eventId(), event.tenantId(), topic, key, json.writeValueAsString(event));
    }
}
