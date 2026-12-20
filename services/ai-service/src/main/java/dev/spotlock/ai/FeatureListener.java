package dev.spotlock.ai;

import java.time.DateTimeException;

import dev.spotlock.events.HoldCreated;
import dev.spotlock.events.OrderConfirmed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
class FeatureListener {
    private static final Logger LOG = LoggerFactory.getLogger(FeatureListener.class);
    private final JsonMapper json;
    private final FeatureStore store;

    FeatureListener(JsonMapper json, FeatureStore store) {
        this.json = json;
        this.store = store;
    }

    @KafkaListener(topics = {HoldCreated.TOPIC, OrderConfirmed.TOPIC, "tickets", "booking.waitlist"},
            groupId = "ai-booking-features-v1")
    public void receive(@Header(KafkaHeaders.RECEIVED_TOPIC) String topic, String message) {
        FeatureEvent event;
        try {
            event = FeatureEvent.decode(json, topic, message).orElse(null);
        } catch (JacksonException | IllegalArgumentException | DateTimeException invalid) {
            // Incoming events may contain private contact details or offer tokens.
            LOG.warn("Skipping malformed feature event on {}", topic);
            return;
        }
        if (event != null) {
            store.record(event);
        }
    }
}
