package dev.spotlock.ai;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.UUID;

import dev.spotlock.ai.application.port.out.PredictionPort;
import dev.spotlock.ai.application.port.out.PredictionPort.Features;
import dev.spotlock.ai.model.BookingHistory;
import dev.spotlock.ai.model.NoShowModel;
import dev.spotlock.ai.model.SyntheticHistory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
class RiskModels {
    private final JdbcTemplate jdbc;
    private final LinkedHashMap<UUID, Trained> models = new LinkedHashMap<>(32, 0.75f, true);

    RiskModels(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record Trained(PredictionPort model, String source, Instant expires) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public Trained forTenant(UUID tenant) {
        synchronized (models) {
            var cached = models.get(tenant);
            if (cached != null && cached.expires().isAfter(Instant.now())) {
                return cached;
            }
        }
        // Allow offline scanners to sync. Require evidence that this session used check-in.
        var history = jdbc.query("""
                SELECT quantity, checkout_seconds, lead_seconds, checked_in
                FROM booking_features b
                WHERE tenant_id = ? AND converted AND NOT cancelled AND NOT failed
                  AND checkout_seconds >= 0 AND lead_seconds >= 0
                  AND ends_at < statement_timestamp() - interval '48 hours'
                  AND EXISTS (SELECT 1 FROM feature_event e WHERE e.tenant_id = b.tenant_id
                              AND e.slot_id = b.slot_id AND e.kind = 'ticket.checked-in')
                ORDER BY ends_at DESC, order_id LIMIT 4000
                """, (row, i) -> new BookingHistory(new Features(row.getInt(1),
                Duration.ofSeconds(row.getLong(2)), Duration.ofSeconds(row.getLong(3))), row.getLong(4) == 0), tenant);
        long missed = history.stream().filter(BookingHistory::noShow).count();
        boolean ready = history.size() >= 100 && missed >= 10 && history.size() - missed >= 10;
        var trained = new Trained(NoShowModel.train(tenant, ready ? history : SyntheticHistory.training()),
                ready ? "TENANT" : "SYNTHETIC", Instant.now().plusSeconds(900));
        synchronized (models) {
            models.put(tenant, trained);
            if (models.size() > 32) {
                models.pollFirstEntry();
            }
        }
        return trained;
    }
}
