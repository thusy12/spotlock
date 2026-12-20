package dev.spotlock.ai.application.port.out;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

public interface PredictionPort {
    Prediction noShow(UUID tenantId, Features booking);

    // Only values known at booking time belong here. Attendance is a training outcome.
    record Features(int quantity, Duration checkoutTime, Duration leadTime) {}

    record Prediction(double probability, String modelVersion, List<String> reasons) {
        public Prediction {
            if (!Double.isFinite(probability) || probability < 0 || probability > 1) {
                throw new IllegalArgumentException("Expected a probability between zero and one");
            }
            reasons = List.copyOf(reasons);
        }
    }
}
