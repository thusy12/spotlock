package dev.spotlock.waitingroom;

import java.time.Instant;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

record Sale(UUID id, UUID offeringId, Instant opensAt, int admissionRatePerMinute, int maxPerPerson) {
    record Settings(@NotNull UUID offeringId, @NotNull Instant opensAt,
                    @Positive int admissionRatePerMinute, @Positive int maxPerPerson) {}
}
