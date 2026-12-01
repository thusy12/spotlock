package dev.spotlock.booking.domain;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SlotGeneratorTest {
    @Test
    void anchorsWeeklyIntervalToTheScheduleAndClipsToRequestedDates() {
        var rule = new WeeklySchedule(LocalDate.parse("2026-11-25"), LocalDate.parse("2026-12-15"),
                2, Map.of(DayOfWeek.MONDAY, Set.of(LocalTime.of(9, 0)),
                          DayOfWeek.FRIDAY, Set.of(LocalTime.of(10, 0))));
        var slots = SlotGenerator.generate(rule, ZoneId.of("Asia/Colombo"), Duration.ofMinutes(60),
                LocalDate.parse("2026-11-28"), LocalDate.parse("2026-12-31"));

        assertEquals(List.of(Instant.parse("2026-12-07T03:30:00Z"), Instant.parse("2026-12-11T04:30:00Z")),
                slots.stream().map(SlotGenerator.Slot::startsAt).toList());
    }

    @ParameterizedTest
    @CsvSource({
        "Europe/Berlin,2026-03-22,2026-04-05,09:00,2026-03-22T08:00:00Z,2026-03-29T07:00:00Z,2026-04-05T07:00:00Z",
        "America/New_York,2026-03-01,2026-03-15,09:00,2026-03-01T14:00:00Z,2026-03-08T13:00:00Z,2026-03-15T13:00:00Z",
        "Australia/Lord_Howe,2026-09-27,2026-10-11,09:00,2026-09-26T22:30:00Z,2026-10-03T22:00:00Z,2026-10-10T22:00:00Z"
    })
    void preservesVenueLocalStartWhenUtcOffsetChanges(String zone, String first, String last, String time,
                                                      String firstInstant, String secondInstant,
                                                      String thirdInstant) {
        var rule = sundayRule(first, last, time);
        var slots = SlotGenerator.generate(rule, ZoneId.of(zone), Duration.ofHours(1),
                rule.validFrom(), rule.validThrough());

        assertEquals(List.of(Instant.parse(firstInstant), Instant.parse(secondInstant), Instant.parse(thirdInstant)),
                slots.stream().map(SlotGenerator.Slot::startsAt).toList());
        assertTrue(slots.stream().allMatch(slot ->
                Duration.between(slot.startsAt(), slot.endsAt()).equals(Duration.ofHours(1))));
    }

    @ParameterizedTest
    @CsvSource({
        "Europe/Berlin,2026-03-29,02:30,2026-10-25,02:30,2026-10-25T00:30:00Z",
        "America/New_York,2026-03-08,02:30,2026-11-01,01:30,2026-11-01T05:30:00Z",
        "Australia/Lord_Howe,2026-10-04,02:15,2026-04-05,01:45,2026-04-04T14:45:00Z"
    })
    void skipsNonexistentTimesAndUsesTheFirstOccurrenceOfRepeatedTimes(
            String zone, String gapDate, String gapTime, String overlapDate, String overlapTime, String expected) {
        var gap = sundayRule(gapDate, gapDate, gapTime);
        var overlap = sundayRule(overlapDate, overlapDate, overlapTime);
        var venueZone = ZoneId.of(zone);

        assertTrue(SlotGenerator.generate(gap, venueZone, Duration.ofHours(1),
                gap.validFrom(), gap.validThrough()).isEmpty());
        Instant start = Instant.parse(expected);
        assertEquals(List.of(new SlotGenerator.Slot(start, start.plus(Duration.ofHours(1)))),
                SlotGenerator.generate(overlap, venueZone, Duration.ofHours(1),
                        overlap.validFrom(), overlap.validThrough()));
    }

    private static WeeklySchedule sundayRule(String from, String through, String time) {
        return new WeeklySchedule(LocalDate.parse(from), LocalDate.parse(through), 1,
                Map.of(DayOfWeek.SUNDAY, Set.of(LocalTime.parse(time))));
    }
}
