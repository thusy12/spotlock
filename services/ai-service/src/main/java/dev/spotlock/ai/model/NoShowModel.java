package dev.spotlock.ai.model;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.Objects;
import java.util.UUID;

import dev.spotlock.ai.application.port.out.PredictionPort;
import org.tribuo.Model;
import org.tribuo.MutableDataset;
import org.tribuo.classification.Label;
import org.tribuo.classification.LabelFactory;
import org.tribuo.classification.sgd.linear.LinearSGDTrainer;
import org.tribuo.classification.sgd.objectives.LogMulticlass;
import org.tribuo.impl.ArrayExample;
import org.tribuo.math.optimisers.AdaGrad;
import org.tribuo.provenance.SimpleDataSourceProvenance;

/** One model per tenant. Only the training caller supplies historical outcomes. */
public final class NoShowModel implements PredictionPort {
    private static final String NO_SHOW = "NO_SHOW";
    private static final String ATTENDED = "ATTENDED";
    private static final LabelFactory LABELS = new LabelFactory();
    private static final String[] NAMES = {"checkout_time", "lead_time", "party_size"};
    private final UUID tenant;
    private final Model<Label> model;

    private NoShowModel(UUID tenant, Model<Label> model) {
        this.tenant = tenant;
        this.model = model;
    }

    public static NoShowModel train(UUID tenant, List<BookingHistory> history) {
        Objects.requireNonNull(tenant);
        long missed = history.stream().filter(BookingHistory::noShow).count();
        if (missed == 0 || missed == history.size()) {
            throw new IllegalArgumentException("Training requires attended and missed bookings");
        }
        var provenance = new SimpleDataSourceProvenance("booking-history-v1", LABELS);
        var dataset = new MutableDataset<Label>(provenance, LABELS);
        for (var row : history) {
            dataset.add(example(row.booking(), new Label(row.noShow() ? NO_SHOW : ATTENDED)));
        }
        var trainer = new LinearSGDTrainer(new LogMulticlass(), new AdaGrad(0.1), 15, 41004L);
        return new NoShowModel(tenant, trainer.train(dataset));
    }

    @Override
    public Prediction noShow(UUID tenantId, Features booking) {
        if (!tenant.equals(tenantId)) {
            throw new IllegalArgumentException("Model unavailable for this tenant");
        }
        BookingHistory.validate(booking);
        var values = inputs(booking);
        double probability = score(values);
        // Vary one input at a time, holding the rest of this booking fixed.
        var reasons = Stream.of(
                impact(values, 0, probability, "Checkout time", "4 minutes"),
                impact(values, 1, probability, "Booking lead time", "14 days"),
                impact(values, 2, probability, "Party size", "2 spots"))
                .filter(effect -> effect.magnitude() >= 0.0001)
                .sorted(Comparator.comparingDouble(Impact::magnitude).reversed())
                .limit(2).map(Impact::reason).toList();
        return new Prediction(probability, "no-show-logistic-v1", reasons.isEmpty()
                ? List.of("No single factor differs materially from the reference booking.") : reasons);
    }

    private record Impact(double magnitude, String reason) {}

    private Impact impact(double[] values, int index, double probability, String field, String reference) {
        var alternative = values.clone();
        alternative[index] = 0.5;
        double difference = probability - score(alternative);
        String direction = difference > 0 ? " raises" : " lowers";
        return new Impact(Math.abs(difference), field + direction + " the estimate compared with " + reference + ".");
    }

    private double score(double[] values) {
        var prediction = model.predict(new ArrayExample<>(LABELS.getUnknownOutput(), NAMES, values));
        return prediction.getOutputScores().get(NO_SHOW).getScore();
    }

    private static ArrayExample<Label> example(Features features, Label label) {
        return new ArrayExample<>(label, NAMES, inputs(features));
    }

    private static double[] inputs(Features features) {
        // Use the same fixed units in training and prediction. No statistics from the test set.
        return new double[] {
            features.checkoutTime().toSeconds() / 480.0,
            features.leadTime().toSeconds() / (28.0 * 86400),
            features.quantity() / 4.0
        };
    }
}
