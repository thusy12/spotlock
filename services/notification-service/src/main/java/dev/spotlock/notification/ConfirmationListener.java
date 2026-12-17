package dev.spotlock.notification;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

import dev.spotlock.events.OrderConfirmed;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class ConfirmationListener {
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC);
    private final JsonMapper json;
    private final OrderClient orders;
    private final EmailSender sender;
    private final String web;

    ConfirmationListener(JsonMapper json, OrderClient orders, EmailSender sender,
                         @Value("${spotlock.web-url}") String web) {
        this.json = json;
        this.orders = orders;
        this.sender = sender;
        this.web = web;
    }

    @KafkaListener(topics = OrderConfirmed.TOPIC, groupId = "notification-confirmations")
    public void receive(String message) {
        var event = json.readTree(message);
        String type = event.path("type").asString("");
        boolean resend = "order.confirmation.resend".equals(type);
        if ((!OrderConfirmed.TYPE.equals(type) && !resend)
                || event.path("version").asInt(0) != OrderConfirmed.VERSION) {
            return;
        }
        var tenant = UUID.fromString(event.path("tenantId").asString(""));
        var order = UUID.fromString(event.path("payload").path("orderId").asString(""));
        var delivery = orders.pending(tenant, order);
        if (delivery == null) {
            return;
        }
        sender.send(delivery.email(), web + "/tickets/" + order + "#ticket=" + delivery.token(),
                calendar(order, delivery, Instant.now()));
        orders.delivered(tenant, order);
    }

    static String calendar(UUID order, OrderClient.Delivery delivery, Instant now) {
        return String.join("\r\n", "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Spotlock//Booking//EN",
                "METHOD:PUBLISH", "BEGIN:VEVENT", "UID:" + order + "@spotlock.test",
                "DTSTAMP:" + UTC.format(now), "DTSTART:" + UTC.format(delivery.startsAt()),
                "DTEND:" + UTC.format(delivery.endsAt()), "SUMMARY:Spotlock booking",
                "END:VEVENT", "END:VCALENDAR", "");
    }
}
