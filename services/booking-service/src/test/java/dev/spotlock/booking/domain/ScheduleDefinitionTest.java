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

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScheduleDefinitionTest {
    private static final LocalDate MONDAY = LocalDate.parse("2026-12-07");
    private static final LocalTime MORNING = LocalTime.of(9, 0);
    private static final ZoneId ZONE = ZoneId.of("Asia/Colombo");

    @Test
    void appliesBlackoutsOneOffSlotsCancellationsAndCapacityOverrides() {
        var recurrence = new WeeklySchedule(MONDAY, MONDAY.plusDays(3), 1, Map.of(
                DayOfWeek.MONDAY, Set.of(MORNING), DayOfWeek.TUESDAY, Set.of(MORNING),
                DayOfWeek.WEDNESDAY, Set.of(MORNING), DayOfWeek.THURSDAY, Set.of(MORNING)));
        var definition = new ScheduleDefinition(recurrence, Set.of(MONDAY.plusDays(1)), Map.of(
                MONDAY.plusDays(1).atTime(11, 0), new ScheduleDefinition.SlotException(ScheduleDefinition.Action.ADD, 4),
                MONDAY.plusDays(2).atTime(MORNING), new ScheduleDefinition.SlotException(ScheduleDefinition.Action.CANCEL, null),
                MONDAY.plusDays(3).atTime(MORNING), new ScheduleDefinition.SlotException(ScheduleDefinition.Action.CAPACITY, 3)));

        assertEquals(List.of(
                slot("2026-12-07T03:30:00Z", 8, false),
                slot("2026-12-08T05:30:00Z", 4, false),
                slot("2026-12-09T03:30:00Z", 8, true),
                slot("2026-12-10T03:30:00Z", 3, false)),
                definition.plan(ZONE, Duration.ofHours(1), 8, MONDAY.atStartOfDay(ZONE).toInstant()));
    }

    @Test
    void limitsGenerationToTheRollingWindowAndExcludesSlotsAlreadyStarted() {
        var recurrence = new WeeklySchedule(MONDAY, MONDAY.plusDays(140), 1,
                Map.of(DayOfWeek.MONDAY, Set.of(MORNING)));
        var definition = new ScheduleDefinition(recurrence, null, null);
        Instant now = MONDAY.atTime(MORNING).atZone(ZONE).toInstant();

        var planned = definition.plan(ZONE, Duration.ofHours(1), 8, now);

        assertEquals(17, planned.size());
        assertEquals(now.plus(Duration.ofDays(7)), planned.getFirst().startsAt());
        assertEquals(now.plus(Duration.ofDays(119)), planned.getLast().startsAt());
    }

    private static ScheduleDefinition.PlannedSlot slot(String when, int capacity, boolean cancelled) {
        Instant start = Instant.parse(when);
        return new ScheduleDefinition.PlannedSlot(start, start.plus(Duration.ofHours(1)), capacity, cancelled);
    }
}
