package dev.spotlock.booking.domain;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** A recurring schedule with inclusive validity dates in the venue's time zone. */
public record WeeklySchedule(LocalDate validFrom, LocalDate validThrough, int intervalWeeks,
                             Map<DayOfWeek, Set<LocalTime>> startTimes) {
    public WeeklySchedule {
        Objects.requireNonNull(validFrom, "validFrom");
        Objects.requireNonNull(validThrough, "validThrough");
        Objects.requireNonNull(startTimes, "startTimes");
        if (validThrough.isBefore(validFrom) || intervalWeeks < 1) {
            throw new IllegalArgumentException("A schedule needs ordered dates and a positive week interval.");
        }
        if (startTimes.isEmpty() || startTimes.values().stream().anyMatch(Set::isEmpty)) {
            throw new IllegalArgumentException("Each scheduled weekday needs at least one start time.");
        }
        startTimes = startTimes.entrySet().stream().collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey, entry -> Set.copyOf(entry.getValue())));
    }
}
