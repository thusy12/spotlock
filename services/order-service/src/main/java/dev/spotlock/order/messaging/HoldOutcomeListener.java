package dev.spotlock.order.messaging;

import java.math.BigDecimal;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import dev.spotlock.events.HoldCreated;
import dev.spotlock.events.HoldExpired;
import dev.spotlock.order.payment.PaymentConfirmation;
import dev.spotlock.order.ticket.TicketSigner;

@Component
public class HoldOutcomeListener {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final PaymentConfirmation payments;
    private final TicketSigner signer;

    HoldOutcomeListener(JdbcTemplate jdbc, JsonMapper json, PaymentConfirmation payments, TicketSigner signer) {
        this.jdbc = jdbc;
        this.json = json;
        this.payments = payments;
        this.signer = signer;
    }

    @KafkaListener(topics = HoldCreated.TOPIC, groupId = "order-hold-outcomes",
            autoStartup = "${spring.kafka.listener.auto-startup:${spotlock.outbox.enabled:true}}",
            properties = "auto.offset.reset=earliest")
    @Transactional
    public void receive(String message) {
        var event = json.readTree(message);
        String type = event.path("type").asString("");
        boolean expired = HoldExpired.TYPE.equals(type);
        if ((!expired && !"hold.converted".equals(type)) || event.path("version").asInt(0) != 1) {
            return;
        }
        var tenant = UUID.fromString(event.path("tenantId").asString(""));
        var payload = event.path("payload");
        var hold = UUID.fromString(payload.path("holdId").asString(""));
        var slot = UUID.fromString(payload.path("slotId").asString(""));
        jdbc.execute("SET LOCAL ROLE spotlock_order_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenant.toString());
        var matches = jdbc.query("""
                SELECT id, status, total, currency, payment_intent_id,
                       (SELECT sum((line->>'quantity')::integer) FROM jsonb_array_elements(tier_snapshot) line),
                       offline_method IS NOT NULL
                FROM checkout_order WHERE tenant_id = ? AND hold_id = ? AND slot_id = ? FOR UPDATE
                """, (row, index) -> new Match(row.getObject(1, UUID.class), row.getString(2),
                row.getBigDecimal(3), row.getString(4), row.getString(5), row.getInt(6), row.getBoolean(7)), tenant, hold, slot);
        if (matches.isEmpty()) {
            return;
        }
        var match = matches.getFirst();
        if (match.quantity() <= 0 || payload.path("quantity").asInt(0) != match.quantity()
                || (!expired && !match.id().toString().equals(payload.path("orderId").asString("")))) {
            return;
        }
        var eventId = UUID.fromString(event.path("eventId").asString(""));
        if (jdbc.update("""
                INSERT INTO processed_hold_event (tenant_id, event_id) VALUES (?, ?) ON CONFLICT DO NOTHING
                """, tenant, eventId) == 0) {
            return;
        }
        boolean confirmed = "CONFIRMED".equals(match.status());
        if (expired && (confirmed || "PENDING_PAYMENT".equals(match.status()))) {
            payments.expired(tenant, match.id(), confirmed && !match.offline(), match.intent(), match.total(), match.currency());
        } else if (!expired && confirmed) {
            for (int position = 1; position <= match.quantity(); position++) {
                var ticket = UUID.randomUUID();
                jdbc.update("""
                        INSERT INTO ticket (tenant_id, id, order_id, slot_id, position, qr_payload)
                        VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (tenant_id, order_id, position) DO NOTHING
                        """, tenant, ticket, match.id(), slot, position, signer.sign(tenant, match.id(), slot, ticket));
            }
        }
    }

    private record Match(UUID id, String status, BigDecimal total, String currency, String intent, int quantity, boolean offline) {}
}
