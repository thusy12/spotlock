package dev.spotlock.waitingroom;

import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class AdmissionScheduler {
    // One atomic rolling window per sale, shared by all scheduler replicas.
    private static final DefaultRedisScript<Long> ADMIT = new DefaultRedisScript<>("""
            local opens = redis.call('HGET', KEYS[1], 'opens')
            if not opens then
                redis.call('ZREM', KEYS[6], ARGV[1])
                return 0
            end
            local clock = redis.call('TIME')
            local now = clock[1] * 1000 + math.floor(clock[2] / 1000)
            if now < tonumber(opens) then return 0 end
            redis.call('ZREMRANGEBYSCORE', KEYS[5], '-inf', now - 60000)
            local room = tonumber(redis.call('HGET', KEYS[1], 'rate')) - redis.call('ZCARD', KEYS[5])
            if room <= 0 then return 0 end
            local entries = redis.call('ZPOPMIN', KEYS[2], math.min(room, 500))
            for i = 1, #entries, 2 do
                redis.call('HSET', KEYS[4], entries[i], now)
                redis.call('ZADD', KEYS[5], now, entries[i])
            end
            local expiry = redis.call('PEXPIRETIME', KEYS[1])
            redis.call('PEXPIREAT', KEYS[4], expiry)
            redis.call('PEXPIREAT', KEYS[5], expiry)
            return #entries / 2
            """, Long.class);

    private final StringRedisTemplate redis;

    AdmissionScheduler(StringRedisTemplate redis) {
        this.redis = redis;
    }

    long admit(UUID sale) {
        return redis.execute(ADMIT, SaleStore.keys(sale), sale.toString());
    }

    @Component
    @EnableScheduling
    @ConditionalOnProperty(name = "spotlock.admissions.scheduled", matchIfMissing = true)
    static class Tick {
        private final AdmissionScheduler scheduler;
        private final StringRedisTemplate redis;

        Tick(AdmissionScheduler scheduler, StringRedisTemplate redis) {
            this.scheduler = scheduler;
            this.redis = redis;
        }

        @Scheduled(fixedDelay = 1000)
        void run() {
            var sales = redis.opsForZSet().rangeByScore(SaleStore.SCHEDULE, 0, System.currentTimeMillis());
            for (String sale : sales) {
                scheduler.admit(UUID.fromString(sale));
            }
        }
    }
}
