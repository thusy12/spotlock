package dev.spotlock.ai;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import dev.spotlock.ai.application.port.out.PredictionPort;
import dev.spotlock.ai.application.port.out.PredictionPort.Features;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@Service
class PredictionService {
    private final JdbcTemplate jdbc;
    private final RiskModels models;
    private final JsonMapper json;

    PredictionService(JdbcTemplate jdbc, RiskModels models, JsonMapper json) {
        this.jdbc = jdbc;
        this.models = models;
        this.json = json;
    }

    record Usage(String month, long predictions, long drafts) {}

    @Transactional(readOnly = true)
    public List<Usage> usage(UUID tenant) {
        scope(tenant);
        return jdbc.query("""
                SELECT to_char(occurred_at AT TIME ZONE 'UTC', 'YYYY-MM'),
                       count(*) FILTER (WHERE kind='prediction'), count(*) FILTER (WHERE kind='draft')
                FROM ai_usage_event WHERE tenant_id=? GROUP BY 1 ORDER BY 1 DESC
                """, (rs, i) -> new Usage(rs.getString(1), rs.getLong(2), rs.getLong(3)), tenant);
    }

    record Estimate(UUID entryId, double attendance, String version) {}

    // Only the booking service knows which entries are still waiting. It applies the
    // live filter and records the proposed order with the manager's decision.
    @Transactional(readOnly = true)
    public List<Estimate> estimates(UUID tenant, UUID slot) {
        scope(tenant);
        var starts = jdbc.query("""
                SELECT starts_at FROM feature_event
                WHERE tenant_id = ? AND slot_id = ? AND kind = 'order.confirmed'
                  AND starts_at > statement_timestamp() ORDER BY occurred_at DESC LIMIT 1
                """, (rs, i) -> rs.getTimestamp(1).toInstant(), tenant, slot);
        if (starts.isEmpty()) {
            return List.of();
        }
        var trained = models.forTenant(tenant);
        if (!"TENANT".equals(trained.source())) {
            return List.of();
        }
        var lead = Duration.between(java.time.Instant.now(), starts.getFirst());
        if (lead.isNegative()) {
            return List.of();
        }
        // Waitlisted groups have no checkout yet. Compare all groups at the same reference duration.
        var scores = new java.util.HashMap<Integer, PredictionPort.Prediction>();
        return jdbc.query("""
                SELECT subject_id, quantity FROM feature_event
                WHERE tenant_id = ? AND slot_id = ? AND kind = 'waitlist.joined'
                """, (rs, i) -> {
            var score = scores.computeIfAbsent(rs.getInt(2), size -> trained.model().noShow(tenant,
                    new Features(size, Duration.ofMinutes(4), lead)));
            return new Estimate(rs.getObject(1, UUID.class), 1 - score.probability(), score.modelVersion());
        }, tenant, slot);
    }

    record Risk(UUID auditId, UUID orderId, double probability, List<String> reasons,
                String modelVersion, String trainingSource) {}
    private record Booking(UUID order, Features inputs) {}
    enum Decision { USEFUL, DISMISSED }

    @Transactional
    public List<Risk> predict(UUID tenant, String actor, UUID slot, UUID order) {
        scope(tenant);
        var bookings = jdbc.query("""
                SELECT order_id, quantity, checkout_seconds, lead_seconds FROM booking_features
                WHERE tenant_id = ? AND slot_id = ? AND (CAST(? AS uuid) IS NULL OR order_id = ?)
                  AND converted AND NOT cancelled AND NOT failed AND checked_in = 0
                  AND starts_at > statement_timestamp() AND checkout_seconds >= 0 AND lead_seconds >= 0
                ORDER BY order_id
                """, (row, i) -> new Booking(row.getObject(1, UUID.class), new Features(row.getInt(2),
                Duration.ofSeconds(row.getLong(3)), Duration.ofSeconds(row.getLong(4)))), tenant, slot, order, order);
        if (bookings.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No eligible bookings");
        }
        var trained = models.forTenant(tenant);
        return bookings.stream().map(booking -> {
            var prediction = trained.model().noShow(tenant, booking.inputs());
            var id = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO prediction_audit (tenant_id, id, order_id, slot_id, requested_by, model,
                        model_version, training_source, input_hash, probability, reasons)
                    VALUES (?, ?, ?, ?, ?, 'NO_SHOW', ?, ?, ?, ?, CAST(? AS jsonb))
                    """, tenant, id, booking.order(), slot, actor, prediction.modelVersion(), trained.source(),
                    hash(booking.inputs()), prediction.probability(), json.writeValueAsString(prediction.reasons()));
            return new Risk(id, booking.order(), prediction.probability(), prediction.reasons(),
                    prediction.modelVersion(), trained.source());
        }).toList();
    }

    @Transactional
    public void decide(UUID tenant, String actor, UUID id, UUID key, Decision decision) {
        scope(tenant);
        var result = jdbc.query("""
                SELECT decision, decision_key FROM prediction_audit
                WHERE tenant_id = ? AND id = ? AND requested_by = ? FOR UPDATE
                """, (row, i) -> new Review(row.getString(1), row.getObject(2, UUID.class)),
                tenant, id, actor).stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (result.decision() != null) {
            if (key.equals(result.key()) && decision.name().equals(result.decision())) {
                return;
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        try {
            jdbc.update("""
                    UPDATE prediction_audit SET decision = ?, decision_key = ?, decided_at = clock_timestamp()
                    WHERE tenant_id = ? AND id = ? AND requested_by = ?
                    """, decision.name(), key, tenant, id, actor);
        } catch (org.springframework.dao.DuplicateKeyException reused) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
    }

    record SessionRisk(UUID slotId, String source, long assessed, double averageProbability) {}

    // MCP reads the last recorded score per active order and never generates a new assessment.
    @Transactional(readOnly = true)
    public List<SessionRisk> sessionRisks(UUID tenant, List<UUID> slots) {
        scope(tenant);
        return jdbc.query("""
                SELECT slot_id, training_source, count(*), avg(probability) FROM (
                    SELECT DISTINCT ON (p.order_id) p.slot_id, p.training_source, p.probability
                    FROM prediction_audit p JOIN booking_features f
                      ON f.tenant_id = p.tenant_id AND f.order_id = p.order_id AND f.slot_id = p.slot_id
                    WHERE p.tenant_id = ? AND p.slot_id = ANY (?::uuid[])
                      AND f.converted AND NOT f.cancelled AND NOT f.failed AND f.checked_in = 0
                    ORDER BY p.order_id, p.created_at DESC, p.id
                ) latest GROUP BY slot_id, training_source ORDER BY slot_id, training_source
                """, (rs, i) -> new SessionRisk(rs.getObject(1, UUID.class), rs.getString(2),
                rs.getLong(3), rs.getDouble(4)), tenant, slots.toArray(UUID[]::new));
    }

    private record Review(String decision, UUID key) {}

    private void scope(UUID tenant) {
        jdbc.execute("SET LOCAL ROLE spotlock_ai_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenant.toString());
    }

    private static String hash(Features features) {
        var values = features.quantity() + "|" + features.checkoutTime().toSeconds() + "|" + features.leadTime().toSeconds();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(values.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
