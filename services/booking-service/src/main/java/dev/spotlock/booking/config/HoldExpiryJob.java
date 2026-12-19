package dev.spotlock.booking.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import dev.spotlock.booking.adapter.out.persistence.HoldLifecycle;
import dev.spotlock.booking.adapter.out.persistence.WaitlistStore;

@Component
class HoldExpiryJob {
    private static final Logger LOG = LoggerFactory.getLogger(HoldExpiryJob.class);
    private final HoldLifecycle holds;
    private final WaitlistStore waitlist;

    HoldExpiryJob(HoldLifecycle holds, WaitlistStore waitlist) {
        this.waitlist = waitlist;
        this.holds = holds;
    }

    @Scheduled(fixedDelayString = "${spotlock.holds.expiry-delay:PT0.5S}",
               initialDelayString = "${spotlock.holds.expiry-initial-delay:PT0.5S}")
    public void releaseExpired() {
        for (var offer : waitlist.due()) {
            try {
                waitlist.expire(offer);
            } catch (RuntimeException ex) {
                LOG.error("Could not expire waitlist offer {}", offer.id(), ex);
            }
        }
        for (var key : holds.due()) {
            try {
                holds.expire(key);
            } catch (RuntimeException ex) {
                LOG.error("Could not expire hold {}", key.holdId(), ex);
            }
        }
    }
}
