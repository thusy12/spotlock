package dev.spotlock.ai.model;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NoShowModelTest {
    private static final UUID TENANT = UUID.fromString("00000000-0000-4000-8000-000000000041");
    private static final double MIN_AUC = 0.78;

    @Test
    void ranksUnseenNoShowsAboveAttendeesOffline() throws IOException {
        var training = SyntheticHistory.training();
        var test = FixedHistory.load();
        var model = NoShowModel.train(TENANT, training);
        var scores = test.stream().map(row -> new Ranking.Score(row.noShow(),
                model.noShow(TENANT, row.booking()).probability())).toList();
        double auc = Ranking.auc(scores);
        System.out.printf(Locale.ROOT, "Synthetic no-show ROC AUC %.4f on %d held-out bookings (minimum %.2f)%n",
                auc, scores.size(), MIN_AUC);
        assertThat(auc).isGreaterThanOrEqualTo(MIN_AUC);

        var repeat = NoShowModel.train(TENANT, SyntheticHistory.training());
        for (int i = 0; i < test.size(); i++) {
            assertThat(repeat.noShow(TENANT, test.get(i).booking()).probability())
                    .isEqualTo(scores.get(i).probability());
        }
        var other = new UUID(0, 1);
        var booking = test.getFirst().booking();
        assertThatThrownBy(() -> model.noShow(other, booking)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesToTrainOnOneOutcome() {
        List<BookingHistory> one = List.of(SyntheticHistory.training().getFirst());
        assertThatThrownBy(() -> NoShowModel.train(TENANT, one)).isInstanceOf(IllegalArgumentException.class);
    }
}
