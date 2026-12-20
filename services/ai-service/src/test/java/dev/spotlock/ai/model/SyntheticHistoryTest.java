package dev.spotlock.ai.model;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

import dev.spotlock.ai.application.port.out.PredictionPort.Features;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SyntheticHistoryTest {
    @Test
    void fixedEvaluationSetIsSeparateFromTraining() throws IOException {
        var training = SyntheticHistory.training();
        assertThat(training).hasSize(4000).isEqualTo(SyntheticHistory.training());
        var inputs = training.stream().map(BookingHistory::booking).collect(Collectors.toSet());
        var test = FixedHistory.load();
        assertThat(test).hasSize(600).noneMatch(row -> inputs.contains(row.booking()));
        assertThat(test.stream().filter(BookingHistory::noShow).count()).isEqualTo(234);
    }

    @Test
    void exportsDemoBookingsWithoutPersonalData() {
        var bytes = new ByteArrayOutputStream();
        SyntheticHistory.exportDemo(new PrintStream(bytes, true, StandardCharsets.UTF_8));
        var lines = bytes.toString(StandardCharsets.UTF_8).lines().toList();
        assertThat(lines).hasSize(101).startsWith("quantity,checkout_seconds,lead_seconds,no_show");
        assertThat(lines.get(1)).isEqualTo("1,116,1943100,true");
    }

    @Test
    void rejectsIncompleteOrImpossibleInputs() {
        var missing = new Features(1, null, Duration.ZERO);
        var negative = new Features(1, Duration.ZERO, Duration.ofSeconds(-1));
        var empty = new Features(0, Duration.ZERO, Duration.ZERO);
        for (var invalid : List.of(missing, negative, empty)) {
            assertThatThrownBy(() -> new BookingHistory(invalid, false)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void rankingCountsTiesAsHalfAndRequiresBothClasses() {
        var positive = new Ranking.Score(true, 0.6);
        var lower = new Ranking.Score(false, 0.1);
        var higher = new Ranking.Score(false, 0.8);
        var tied = new Ranking.Score(false, 0.6);
        assertThat(Ranking.auc(List.of(positive, lower))).isOne();
        assertThat(Ranking.auc(List.of(positive, higher))).isZero();
        assertThat(Ranking.auc(List.of(positive, tied, lower))).isEqualTo(0.75);
        assertThatThrownBy(() -> Ranking.auc(List.of(positive))).isInstanceOf(IllegalArgumentException.class);
    }
}
