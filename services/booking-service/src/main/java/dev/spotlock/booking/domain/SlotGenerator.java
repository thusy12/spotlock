package dev.spotlock.booking.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import static java.time.DayOfWeek.MONDAY;
import static java.time.temporal.ChronoUnit.DAYS;
import static java.time.temporal.TemporalAdjusters.previousOrSame;

public final class SlotGenerator {
    private SlotGenerator() {}

    public static List<Slot> generate(WeeklySchedule schedule, ZoneId venueZone, Duration duration,
                                     LocalDate from, LocalDate through) {
        if (duration.isZero() || duration.isNegative() || through.isBefore(from)) {
            throw new IllegalArgumentException("Use a positive slot duration and an ordered date range.");
        }

        LocalDate first = from.isAfter(schedule.validFrom()) ? from : schedule.validFrom();
        LocalDate last = through.isBefore(schedule.validThrough()) ? through : schedule.validThrough();
        LocalDate anchor = schedule.validFrom().with(previousOrSame(MONDAY));
        var zoneRules = venueZone.getRules();
        var slots = new ArrayList<Slot>();

        long dayCount = DAYS.between(first, last);
        for (long index = 0; index <= dayCount; index++) {
            LocalDate date = first.plusDays(index);
            long week = DAYS.between(anchor, date) / 7;
            if (week % schedule.intervalWeeks() != 0) {
                continue;
            }
            for (var time : schedule.startTimes().getOrDefault(date.getDayOfWeek(), Set.of())) {
                var localStart = date.atTime(time);
                var offsets = zoneRules.getValidOffsets(localStart);
                // Skip spring-forward gaps and use the first occurrence during a fall-back overlap.
                if (!offsets.isEmpty()) {
                    Instant start = localStart.toInstant(offsets.getFirst());
                    slots.add(new Slot(start, start.plus(duration)));
                }
            }
        }
        slots.sort(Comparator.comparing(Slot::startsAt));
        return List.copyOf(slots);
    }

    public record Slot(Instant startsAt, Instant endsAt) {}
}
