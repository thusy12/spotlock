package dev.spotlock.booking.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import dev.spotlock.booking.adapter.out.persistence.HoldLifecycle;

@Component
class HoldExpiryJob {
    private static final Logger LOG = LoggerFactory.getLogger(HoldExpiryJob.class);
    private final HoldLifecycle holds;

    HoldExpiryJob(HoldLifecycle holds) {
        this.holds = holds;
    }

    @Scheduled(fixedDelayString = "${spotlock.holds.expiry-delay:PT0.5S}",
               initialDelayString = "${spotlock.holds.expiry-initial-delay:PT0.5S}")
    public void releaseExpired() {
        for (var key : holds.due()) {
            try {
                holds.expire(key);
            } catch (RuntimeException ex) {
                LOG.error("Could not expire hold {}", key.holdId(), ex);
            }
        }
    }
}
