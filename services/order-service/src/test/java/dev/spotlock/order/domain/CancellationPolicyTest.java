package dev.spotlock.order.domain;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CancellationPolicyTest {
    private static final Instant START = Instant.parse("2027-01-10T04:30:00Z");
    private static final BigDecimal TOTAL = new BigDecimal("9000.00");

    @ParameterizedTest(name = "{0} seconds before start refunds LKR {1}")
    @CsvSource({"172801,9000.00", "172800,9000.00", "172799,4500.00",
                "86401,4500.00", "86400,4500.00", "86399,0.00"})
    void usesInclusiveDeadlines(long seconds, String expected) {
        assertThat(CancellationPolicy.DEFAULT.refund(TOTAL, "LKR", START, START.minusSeconds(seconds)))
                .isEqualByComparingTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"0.00,LKR,0.00", "99.98,LKR,49.99", "99.99,LKR,50.00", "999,JPY,500", "99.999,KWD,50.000"})
    void roundsOnceInTheOrderCurrency(String total, String currency, String expected) {
        assertThat(CancellationPolicy.DEFAULT.refund(new BigDecimal(total), currency, START,
                START.minus(Duration.ofHours(30)))).isEqualByComparingTo(expected);
    }

    @Test
    void usesConfiguredCutoffsAndPercentage() {
        var policy = new CancellationPolicy(72, 25, 36, true);
        assertThat(policy.refund(TOTAL, "LKR", START, START.minus(Duration.ofHours(36))))
                .isEqualByComparingTo("2250.00");
    }

    @ParameterizedTest
    @CsvSource({"2027-03-26T10:00,2027-03-28T10:00,4500", "2027-10-29T10:30,2027-10-31T10:00,9000"})
    void comparesElapsedTimeAcrossBerlinClockChanges(String cancel, String start, String expected) {
        var zone = java.time.ZoneId.of("Europe/Berlin");
        var session = java.time.LocalDateTime.parse(start).atZone(zone).toInstant();
        var requested = java.time.LocalDateTime.parse(cancel).atZone(zone).toInstant();
        assertThat(CancellationPolicy.DEFAULT.refund(TOTAL, "LKR", session, requested))
                .isEqualByComparingTo(expected);
    }

    @Test
    void rejectsInvalidPolicyAndStartedSessions() {
        assertThatThrownBy(() -> new CancellationPolicy(24, 50, 48, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CancellationPolicy(48, 101, 24, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CancellationPolicy.DEFAULT.refund(TOTAL, "LKR", START, START))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
