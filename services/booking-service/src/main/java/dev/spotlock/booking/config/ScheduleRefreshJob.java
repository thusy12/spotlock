package dev.spotlock.booking.config;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import dev.spotlock.booking.adapter.out.persistence.ScheduleStore;

@Component
@EnableScheduling
class ScheduleRefreshJob {
    private static final Logger LOG = LoggerFactory.getLogger(ScheduleRefreshJob.class);
    private final ScheduleStore schedules;

    ScheduleRefreshJob(ScheduleStore schedules) {
        this.schedules = schedules;
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1M")
    void refresh() {
        Instant now = Instant.now();
        for (var key : schedules.due(now)) {
            try {
                schedules.refresh(key, now);
            } catch (RuntimeException exception) {
                LOG.error("Could not refresh offering schedule {}", key.offeringId(), exception);
            }
        }
    }
}
