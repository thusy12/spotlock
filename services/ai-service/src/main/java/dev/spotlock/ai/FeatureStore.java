package dev.spotlock.ai;

import java.sql.Timestamp;
import java.time.Instant;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class FeatureStore {
    private final JdbcTemplate jdbc;

    FeatureStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void record(FeatureEvent event) {
        jdbc.execute("SET LOCAL ROLE spotlock_ai_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, event.tenant().toString());
        jdbc.update("""
                INSERT INTO feature_event (tenant_id, event_id, kind, subject_id, slot_id, hold_id, order_id,
                                           quantity, occurred_at, starts_at, ends_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, event.tenant(), event.event(), event.kind(), event.subject(), event.slot(), event.hold(),
                event.order(), event.quantity(), Timestamp.from(event.occurredAt()), timestamp(event.startsAt()),
                timestamp(event.endsAt()));
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }
}
