package dev.spotlock.booking.adapter.in.messaging;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import dev.spotlock.booking.adapter.out.persistence.WebhookStore;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class WebhookListener {
    private static final Set<String> TYPES = Set.of("order.confirmed", "order.failed", "order.cancelled",
            "order.refunded", "ticket.checked-in", "waitlist.joined", "waitlist.offer-created",
            "waitlist.offer-accepted", "waitlist.offer-expired");
    private static final Set<String> FIELDS = Set.of("orderId", "slotId", "ticketId", "entryId", "offerId",
            "quantity", "startsAt", "endsAt", "scannedAt", "result");
    private final WebhookStore hooks;
    private final JsonMapper json;

    public WebhookListener(WebhookStore hooks, JsonMapper json) {
        this.hooks = hooks;
        this.json = json;
    }

    @KafkaListener(topics = {"orders", "tickets", "booking.waitlist"}, groupId = "tenant-webhooks-v1",
            properties = "auto.offset.reset=earliest")
    public void receive(String message) {
        var event = json.readTree(message);
        if (event == null || event.path("version").asInt(0) != 1 || !TYPES.contains(event.path("type").asString(""))) {
            return;
        }
        var tenant = UUID.fromString(event.path("tenantId").asString());
        var id = UUID.fromString(event.path("eventId").asString());
        var at = Instant.parse(event.path("occurredAt").asString());
        // Never forward a guest email, offer token or payment details.
        var envelope = json.createObjectNode().put("tenantId", tenant.toString()).put("eventId", id.toString())
                .put("version", 1).put("type", event.get("type").asString()).put("occurredAt", at.toString())
                .put("correlationId", id.toString());
        var data = envelope.putObject("payload");
        for (String field : FIELDS) {
            var value = event.path("payload").path(field);
            if (value.isString() || value.isNumber()) {
                data.set(field, value);
            }
        }
        hooks.enqueue(tenant, id, at, json.writeValueAsString(envelope));
    }

    @Scheduled(initialDelayString = "${spotlock.webhook.initial-delay:PT10S}", fixedDelayString = "PT5S")
    public void dispatch() {
        hooks.due().forEach(hooks::deliver);
    }
}
