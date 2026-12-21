package dev.spotlock.gateway;

import java.time.Duration;
import java.util.UUID;

import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.json.JsonMapper;

@RestController
class SeatEvents {
    private final Sinks.Many<Change> changes = Sinks.many().multicast().directBestEffort();
    private final JsonMapper json;

    SeatEvents(JsonMapper json) {
        this.json = json;
    }

    // Each gateway needs its own copy, including when a browser reconnects to a different replica.
    @KafkaListener(topics = "booking.slots", groupId = "seat-stream-${random.uuid}")
    void receive(String message) {
        var event = json.readTree(message);
        if ("seat.state-changed".equals(event.path("type").asString())) {
            changes.tryEmitNext(json.treeToValue(event.get("payload"), Change.class));
        }
    }

    @GetMapping(value = "/public/{slug}/slots/{slot}/seat-events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    Flux<ServerSentEvent<Delta>> stream(@PathVariable String slug, @PathVariable UUID slot) {
        var updates = changes.asFlux()
                .filter(change -> slug.equals(change.slug()) && slot.equals(change.slotId()))
                .onBackpressureBuffer(128)
                .map(change -> ServerSentEvent.builder(new Delta(change.seatId(), change.version(), change.state()))
                        .event("seat").build());
        var heartbeat = Flux.interval(Duration.ZERO, Duration.ofSeconds(15))
                .map(tick -> ServerSentEvent.<Delta>builder().comment("keep-alive").build());
        return Flux.merge(updates, heartbeat);
    }

    record Change(String slug, UUID slotId, String seatId, long version, String state) {}
    record Delta(String seatId, long version, String state) {}
}
