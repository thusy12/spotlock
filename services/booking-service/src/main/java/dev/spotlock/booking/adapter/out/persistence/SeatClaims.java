package dev.spotlock.booking.adapter.out.persistence;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
class SeatClaims {
    private static final Logger LOG = LoggerFactory.getLogger(SeatClaims.class);
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>("""
            if redis.call('get', KEYS[1]) == ARGV[1] then
                return redis.call('del', KEYS[1])
            end
            return 0
            """, Long.class);
    private final StringRedisTemplate redis;

    SeatClaims(StringRedisTemplate redis) {
        this.redis = redis;
    }

    void acquire(UUID tenant, UUID slot, String seat, UUID hold, Duration ttl) {
        String key = key(tenant, slot, seat);
        if (ttl.toMillis() < 1) {
            throw new HoldStore.Rejected(HoldStore.Reason.SLOT_UNAVAILABLE);
        }
        try {
            if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, hold.toString(), ttl))) {
                throw new HoldStore.Rejected(HoldStore.Reason.SLOT_UNAVAILABLE);
            }
        } catch (DataAccessException failure) {
            throw new HoldStore.Rejected(HoldStore.Reason.REDIS_UNAVAILABLE);
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    remove(key, hold);
                }
            }
        });
    }

    void releaseOnCommit(UUID tenant, UUID slot, String seat, UUID hold) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                remove(key(tenant, slot, seat), hold);
            }
        });
    }

    private static String key(UUID tenant, UUID slot, String seat) {
        return "spotlock:seat:" + tenant + ":" + slot + ":" + seat;
    }

    private void remove(String key, UUID hold) {
        try {
            redis.execute(RELEASE, List.of(key), hold.toString());
        } catch (DataAccessException failure) {
            LOG.warn("Seat claim cleanup failed for hold {}. Redis expiry will release it.", hold);
        }
    }
}
