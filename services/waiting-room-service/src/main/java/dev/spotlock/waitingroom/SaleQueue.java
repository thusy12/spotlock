package dev.spotlock.waitingroom;

import java.security.SecureRandom;
import java.util.UUID;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

@Service
class SaleQueue {
    // Negative random scores form the early lottery. Positive sequence numbers are strict FIFO.
    // Redis serializes TIME, deduplication, allocation and rank lookup across all service replicas.
    private static final DefaultRedisScript<String> POSITION = new DefaultRedisScript<>("""
            local opens = redis.call('HGET', KEYS[1], 'opens')
            if not opens then return nil end
            local now = redis.call('TIME')
            local early = now[1] * 1000 + math.floor(now[2] / 1000) < tonumber(opens)
            local visitor = ARGV[1]
            if ARGV[2] ~= '' then
                local prior = redis.call('HGET', KEYS[3], ARGV[2])
                if prior then
                    visitor = prior
                else
                    local score = ARGV[3]
                    if not early then score = redis.call('HINCRBY', KEYS[1], 'sequence', 1) end
                    redis.call('ZADD', KEYS[2], score, visitor)
                    redis.call('HSET', KEYS[3], ARGV[2], visitor)
                    local expiry = redis.call('PEXPIRETIME', KEYS[1])
                    redis.call('PEXPIREAT', KEYS[2], expiry)
                    redis.call('PEXPIREAT', KEYS[3], expiry)
                end
            end
            local rank = redis.call('ZRANK', KEYS[2], visitor)
            if not rank then return nil end
            return visitor .. ':' .. (rank + 1) .. ':' .. tostring(early)
            """, String.class);

    private final StringRedisTemplate redis;
    private final SecureRandom random = new SecureRandom();

    SaleQueue(StringRedisTemplate redis) {
        this.redis = redis;
    }

    Position join(UUID sale, String key) {
        return position(sale, UUID.randomUUID(), key, -1 - random.nextLong(1L << 52));
    }

    Position lookup(UUID sale, UUID visitor) {
        return position(sale, visitor, "", 0);
    }

    private Position position(UUID sale, UUID visitor, String key, long score) {
        String result = redis.execute(POSITION, SaleStore.keys(sale), visitor.toString(), key, Long.toString(score));
        if (result == null) {
            throw SaleStore.missing();
        }
        String[] fields = result.split(":");
        return new Position(UUID.fromString(fields[0]), Long.parseLong(fields[1]), Boolean.parseBoolean(fields[2]));
    }

    record Position(UUID visitorId, long position, boolean provisional) {}
}
