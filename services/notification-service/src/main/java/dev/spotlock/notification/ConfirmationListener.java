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
    private static final java.util.Set<String> ORDER_MAIL = java.util.Set.of(
            OrderConfirmed.TYPE, "order.confirmation.resend", "order.cancelled", "order.refunded", "order.reminder");
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC);
    private final JsonMapper json;
    private final OrderClient orders;
    private final BookingClient bookings;
    private final EmailSender sender;
    private final String web;

    ConfirmationListener(JsonMapper json, OrderClient orders, BookingClient bookings, EmailSender sender,
                         @Value("${spotlock.web-url}") String web) {
        this.json = json;
        this.orders = orders;
        this.bookings = bookings;
        this.sender = sender;
        this.web = web.endsWith("/") ? web.substring(0, web.length() - 1) : web;
    }

    @KafkaListener(topics = OrderConfirmed.TOPIC, groupId = "notification-confirmations")
    public void receive(String message) {
        var event = json.readTree(message);
        if (event.path("version").asInt(0) != OrderConfirmed.VERSION) {
            return;
        }
        String type = event.path("type").asString("");
        var payload = event.path("payload");
        if (!ORDER_MAIL.contains(type)) {
            return;
        }
        var tenant = UUID.fromString(event.path("tenantId").asString(""));
        var order = UUID.fromString(payload.path("orderId").asString(""));
        var slot = UUID.fromString(payload.path("slotId").asString(""));
        switch (type) {
            case "order.reminder" -> notice(tenant, order, slot, OrderClient.Kind.REMINDER);
            case "order.cancelled" -> notice(tenant, order, slot, OrderClient.Kind.CANCELLATION);
            case "order.refunded" -> notice(tenant, order, slot, OrderClient.Kind.REFUND);
            default -> confirmation(tenant, order, slot);
        }
    }

    private void confirmation(UUID tenant, UUID order, UUID slot) {
        var delivery = orders.pending(tenant, order);
        if (delivery != null) {
            var session = bookings.session(tenant, slot);
            sender.send(delivery.email(), EmailTemplates.confirmed(session,
                    web + "/tickets/" + order + "#ticket=" + delivery.token(), calendar(order, delivery, Instant.now())));
            orders.delivered(tenant, order);
        }
    }

    private void notice(UUID tenant, UUID order, UUID slot, OrderClient.Kind kind) {
        var notice = orders.pending(tenant, order, kind);
        if (notice != null) {
            var session = bookings.session(tenant, slot);
            var message = kind == OrderClient.Kind.REMINDER
                    ? EmailTemplates.reminder(session, web + "/tickets/" + order + "#ticket=" + notice.token())
                    : EmailTemplates.notice(session, order, kind, notice);
            sender.send(notice.email(), message);
            orders.delivered(tenant, order, kind);
        }
    }

    @KafkaListener(topics = "booking.waitlist", groupId = "notification-waitlist")
    public void waitlist(String message) {
        var event = json.readTree(message);
        if (!"waitlist.offer-created".equals(event.path("type").asString("")) || event.path("version").asInt(0) != 1) {
            return;
        }
        var tenant = UUID.fromString(event.path("tenantId").asString(""));
        var id = UUID.fromString(event.path("payload").path("offerId").asString(""));
        var offer = bookings.pending(tenant, id);
        if (offer != null) {
            var session = bookings.session(tenant, offer.slotId());
            if (offer.expiresAt().isAfter(Instant.now())) {
                String link = web + "/" + offer.slug() + "/" + offer.offeringId() + "#offer=" + id + "&token=" + offer.token();
                sender.send(offer.email(), EmailTemplates.offer(session, offer, link));
                bookings.delivered(tenant, id);
            }
        }
    }

    static String calendar(UUID order, OrderClient.Delivery delivery, Instant now) {
        return String.join("\r\n", "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Spotlock//Booking//EN",
                "METHOD:PUBLISH", "BEGIN:VEVENT", "UID:" + order + "@spotlock.test",
                "DTSTAMP:" + UTC.format(now), "DTSTART:" + UTC.format(delivery.startsAt()),
                "DTEND:" + UTC.format(delivery.endsAt()), "SUMMARY:Spotlock booking",
                "END:VEVENT", "END:VCALENDAR", "");
    }
}
