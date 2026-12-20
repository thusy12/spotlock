package dev.spotlock.ai.model;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

import dev.spotlock.ai.application.port.out.PredictionPort.Features;

final class FixedHistory {
    private FixedHistory() {}

    static List<BookingHistory> load() throws IOException {
        var resource = Objects.requireNonNull(FixedHistory.class.getResourceAsStream("/no-show-v1.csv"));
        try (var reader = new BufferedReader(new InputStreamReader(resource, StandardCharsets.UTF_8))) {
            if (!"quantity,checkout_seconds,lead_seconds,no_show".equals(reader.readLine())) {
                throw new IllegalArgumentException("Unexpected history columns");
            }
            return reader.lines().map(FixedHistory::parse).toList();
        }
    }

    private static BookingHistory parse(String line) {
        String[] fields = line.split(",", -1);
        if (fields.length != 4 || !List.of("true", "false").contains(fields[3])) {
            throw new IllegalArgumentException("Invalid history row");
        }
        var features = new Features(Integer.parseInt(fields[0]), Duration.ofSeconds(Long.parseLong(fields[1])),
                Duration.ofSeconds(Long.parseLong(fields[2])));
        return new BookingHistory(features, Boolean.parseBoolean(fields[3]));
    }
}
