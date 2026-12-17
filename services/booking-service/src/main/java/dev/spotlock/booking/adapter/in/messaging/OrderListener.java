package dev.spotlock.booking.adapter.in.messaging;

import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import dev.spotlock.booking.adapter.out.persistence.HoldLifecycle;
import dev.spotlock.events.OrderConfirmed;

@Component
@ConditionalOnProperty(name = "spotlock.orders.listener-enabled", matchIfMissing = true)
public class OrderListener {
    private final HoldLifecycle holds;
    private final JsonMapper json;

    OrderListener(HoldLifecycle holds, JsonMapper json) {
        this.holds = holds;
        this.json = json;
    }

    @KafkaListener(topics = OrderConfirmed.TOPIC, groupId = "booking-order-confirmations",
            properties = "auto.offset.reset=earliest")
    public void receive(String message) {
        var event = json.readTree(message);
        var type = event.path("type").asString("");
        boolean failed = "order.failed".equals(type);
        boolean cancelled = "order.cancelled".equals(type);
        if ((!failed && !cancelled && !OrderConfirmed.TYPE.equals(type))
                || event.path("version").asInt(0) != OrderConfirmed.VERSION) {
            return;
        }
        var tenant = UUID.fromString(event.path("tenantId").asString(""));
        var order = json.treeToValue(event.path("payload"), OrderConfirmed.class);
        if (order.orderId() == null || order.holdId() == null || order.slotId() == null || order.quantity() <= 0) {
            throw new IllegalArgumentException("Invalid order confirmation");
        }
        var eventId = UUID.fromString(event.path("eventId").asString(""));
        if (cancelled) {
            holds.cancelSale(tenant, order);
        } else if (failed) {
            holds.release(eventId, tenant, order);
        } else {
            holds.convert(eventId, tenant, order);
        }
    }
}
