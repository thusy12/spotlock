package dev.spotlock.ai;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.spotlock.ai.application.port.out.PredictionPort.Prediction;
import dev.spotlock.events.EventEnvelope;
import dev.spotlock.events.OrderConfirmed;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class FeatureEventTest {
    private final JsonMapper json = new JsonMapper();
    private final UUID tenant = UUID.randomUUID();
    private final UUID slot = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private final UUID hold = UUID.randomUUID();

    private String message(String kind, Object payload) {
        return json.writeValueAsString(new EventEnvelope<>(UUID.randomUUID(), kind, 1, Instant.now(),
                tenant, "test", payload));
    }

    @Test
    void acceptsLegacyOrdersWithoutInventingScheduleTimes() {
        var event = FeatureEvent.decode(json, "orders", message("order.confirmed",
                Map.of("holdId", hold, "orderId", order, "slotId", slot, "quantity", 2))).orElseThrow();
        assertThat(event.order()).isEqualTo(order);
        assertThat(event.startsAt()).isNull();
        assertThat(event.endsAt()).isNull();
    }

    @Test
    void ignoresUnknownTopicsVersionsAndUnlinkedScans() {
        var body = message("order.confirmed", new OrderConfirmed(order, hold, slot, 1));
        assertThat(FeatureEvent.decode(json, "tickets", body)).isEmpty();
        assertThat(FeatureEvent.decode(json, "orders", body.replace("version", "futureVersion"))).isEmpty();
        assertThat(FeatureEvent.decode(json, "tickets", message("ticket.checked-in",
                Map.of("result", "VALID", "ticketId", order, "slotId", slot)))).isEmpty();
    }

    @Test
    void waitlistFeaturesExcludeContactDetails() {
        var event = FeatureEvent.decode(json, "booking.waitlist", message("waitlist.joined",
                Map.of("entryId", hold, "slotId", slot, "quantity", 3, "email", "private@example.org"))).orElseThrow();
        assertThat(event.quantity()).isEqualTo(3);
        assertThat(event.toString()).doesNotContain("private@example.org");
    }

    @Test
    void rejectsMalformedInputButPropagatesStorageFailuresForRetry() {
        var store = mock(FeatureStore.class);
        var listener = new FeatureListener(json, store);
        listener.receive("orders", "invalid");
        listener.receive("orders", message("order.confirmed", new OrderConfirmed(order, hold, slot, 0)));
        verifyNoInteractions(store);
        doThrow(new IllegalStateException("database unavailable")).when(store).record(any());
        assertThatThrownBy(() -> listener.receive("orders", message("order.confirmed",
                new OrderConfirmed(order, hold, slot, 1)))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void probabilityMustBeFiniteAndInRange() {
        for (double invalid : new double[] {-0.1, 1.1, Double.NaN}) {
            assertThatThrownBy(() -> new Prediction(invalid, "test", List.of()))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
