package dev.spotlock.booking.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

public record ScheduleDefinition(WeeklySchedule recurrence, Set<LocalDate> blackoutDates,
                                 Map<LocalDateTime, SlotException> slotExceptions) {
    public ScheduleDefinition {
        Objects.requireNonNull(recurrence, "recurrence");
        blackoutDates = blackoutDates == null ? Set.of() : Set.copyOf(blackoutDates);
        slotExceptions = slotExceptions == null ? Map.of() : Map.copyOf(slotExceptions);
    }

    public List<PlannedSlot> plan(ZoneId zone, Duration duration, int capacity, Instant now) {
        LocalDate first = now.atZone(zone).toLocalDate();
        LocalDate last = first.plusDays(119);
        var planned = new TreeMap<Instant, PlannedSlot>();

        for (var slot : SlotGenerator.generate(recurrence, zone, duration, first, last)) {
            if (slot.startsAt().isAfter(now) && !blackoutDates.contains(slot.startsAt().atZone(zone).toLocalDate())) {
                planned.put(slot.startsAt(), new PlannedSlot(slot.startsAt(), slot.endsAt(), capacity, false));
            }
        }

        slotExceptions.forEach((localStart, exception) -> {
            LocalDate date = localStart.toLocalDate();
            var offsets = zone.getRules().getValidOffsets(localStart);
            if (date.isBefore(first) || date.isAfter(last) || offsets.isEmpty()) {
                return;
            }
            Instant start = localStart.toInstant(offsets.getFirst());
            if (!start.isAfter(now)) {
                return;
            }
            switch (exception.action()) {
                case ADD -> planned.put(start, new PlannedSlot(start, start.plus(duration), exception.capacity(), false));
                case CANCEL -> planned.computeIfPresent(start, (key, slot) ->
                        new PlannedSlot(start, slot.endsAt(), slot.capacity(), true));
                case CAPACITY -> planned.computeIfPresent(start, (key, slot) ->
                        new PlannedSlot(start, slot.endsAt(), exception.capacity(), false));
            }
        });

        return List.copyOf(planned.values());
    }

    public enum Action { ADD, CANCEL, CAPACITY }

    public record SlotException(Action action, Integer capacity) {
        public SlotException {
            if (action == null || (action == Action.CANCEL
                    ? capacity != null
                    : capacity == null || capacity < 1)) {
                throw new IllegalArgumentException("ADD and CAPACITY require a positive capacity; CANCEL omits it.");
            }
        }
    }

    public record PlannedSlot(Instant startsAt, Instant endsAt, int capacity, boolean cancelled) {}
}
