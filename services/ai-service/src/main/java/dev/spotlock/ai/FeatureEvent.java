package dev.spotlock.ai;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import dev.spotlock.events.HoldCreated;
import dev.spotlock.events.OrderConfirmed;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

record FeatureEvent(UUID tenant, UUID event, String kind, UUID subject, UUID slot, UUID hold,
                    UUID order, int quantity, Instant occurredAt, Instant startsAt, Instant endsAt) {
    static Optional<FeatureEvent> decode(JsonMapper mapper, String topic, String message) {
        var envelope = mapper.readTree(message);
        if (envelope == null || envelope.path("version").asInt(0) != 1) {
            return Optional.empty();
        }
        String kind = envelope.path("type").asString("");
        var data = envelope.path("payload");
        String subject = subjectField(topic, kind, data);
        if (subject == null) {
            return Optional.empty();
        }
        boolean sale = OrderConfirmed.TOPIC.equals(topic) || "hold.converted".equals(kind);
        boolean scan = "tickets".equals(topic);
        int quantity = scan ? 1 : data.path("quantity").asInt(0);
        if (quantity < 1) {
            throw new IllegalArgumentException("Expected a positive quantity");
        }
        return Optional.of(new FeatureEvent(id(envelope, "tenantId"), id(envelope, "eventId"), kind,
                id(data, subject), id(data, "slotId"),
                sale || HoldCreated.TOPIC.equals(topic) ? id(data, "holdId") : null,
                sale || scan ? id(data, "orderId") : null, quantity,
                Instant.parse(envelope.path("occurredAt").asString("")),
                time(data, "startsAt"), time(data, "endsAt")));
    }

    private static String subjectField(String topic, String kind, JsonNode data) {
        return switch (topic) {
            case HoldCreated.TOPIC -> switch (kind) {
                case HoldCreated.TYPE, "hold.expired", "hold.released", "hold.converted" -> "holdId";
                default -> null;
            };
            case OrderConfirmed.TOPIC -> switch (kind) {
                case OrderConfirmed.TYPE, "order.cancelled", "order.failed" -> "orderId";
                default -> null;
            };
            case "booking.waitlist" -> "waitlist.joined".equals(kind) ? "entryId" : null;
            case "tickets" -> "ticket.checked-in".equals(kind) && "VALID".equals(data.path("result").asString(""))
                    && data.hasNonNull("orderId") ? "ticketId" : null;
            default -> null;
        };
    }

    private static UUID id(JsonNode data, String field) {
        return UUID.fromString(data.path(field).asString(""));
    }

    private static Instant time(JsonNode data, String field) {
        return data.hasNonNull(field) ? Instant.parse(data.path(field).asString("")) : null;
    }
}
