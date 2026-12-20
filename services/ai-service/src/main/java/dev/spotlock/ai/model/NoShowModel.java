package dev.spotlock.ai.model;

import java.util.List;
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
        var prediction = model.predict(example(booking, LABELS.getUnknownOutput()));
        var probability = prediction.getOutputScores().get(NO_SHOW).getScore();
        return new Prediction(probability, "no-show-logistic-v1", List.of());
    }

    private static ArrayExample<Label> example(Features features, Label label) {
        // Use the same fixed units in training and prediction. No statistics from the test set.
        double[] values = {
            features.checkoutTime().toSeconds() / 480.0,
            features.leadTime().toSeconds() / (28.0 * 86400),
            features.quantity() / 4.0
        };
        return new ArrayExample<>(label, NAMES, values);
    }
}
