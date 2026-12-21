package dev.spotlock.waitingroom;

import java.security.SecureRandom;
import java.util.UUID;
import java.time.Instant;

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
            local nowMs = now[1] * 1000 + math.floor(now[2] / 1000)
            local admitted = redis.call('HGET', KEYS[4], visitor)
            if admitted then
                return table.concat({visitor, '0', 'false', '0', admitted, redis.call('HGET', KEYS[1], 'tenant'),
                    redis.call('HGET', KEYS[1], 'offering'), redis.call('HGET', KEYS[1], 'limit')}, ':')
            end
            local rank = redis.call('ZRANK', KEYS[2], visitor)
            if not rank then return nil end
            local rate = tonumber(redis.call('HGET', KEYS[1], 'rate'))
            local wait = math.max(0, tonumber(opens) - nowMs)
            local window = redis.call('ZRANGEBYSCORE', KEYS[5], '(' .. (nowMs - 60000), '+inf', 'WITHSCORES', 'LIMIT', 0, 1)
            local index = rank + redis.call('ZCOUNT', KEYS[5], '(' .. (nowMs - 60000), '+inf')
            if index >= rate then
                local first = tonumber(window[2]) or (nowMs + wait)
                wait = first + math.floor(index / rate) * 60000 - nowMs
            end
            return table.concat({visitor, rank + 1, tostring(early), math.ceil(wait / 1000)}, ':')
            """, String.class);

    private static final DefaultRedisScript<String> COUNTS = new DefaultRedisScript<>("""
            if redis.call('HGET', KEYS[1], 'tenant') ~= ARGV[1] then return nil end
            return table.concat({redis.call('ZCARD', KEYS[2]), redis.call('HLEN', KEYS[4]),
                redis.call('HGET', KEYS[1], 'blocked') or '0'}, ':')
            """, String.class);

    record Counts(long waiting, long admitted, long blocked) {}

    Counts counts(UUID tenant, UUID sale) {
        String result = redis.execute(COUNTS, SaleStore.keys(sale), tenant.toString());
        if (result == null) {
            throw SaleStore.missing();
        }
        String[] fields = result.split(":");
        return new Counts(Long.parseLong(fields[0]), Long.parseLong(fields[1]), Long.parseLong(fields[2]));
    }

    private final StringRedisTemplate redis;
    private final SecureRandom random = new SecureRandom();

    private final AdmissionPass passes;

    SaleQueue(StringRedisTemplate redis, AdmissionPass passes) {
        this.passes = passes;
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
        UUID id = UUID.fromString(fields[0]);
        if (fields.length == 4) {
            return new Position(id, Long.parseLong(fields[1]), Boolean.parseBoolean(fields[2]),
                    Long.parseLong(fields[3]), null, null);
        }
        Instant issued = Instant.ofEpochMilli(Long.parseLong(fields[4]));
        Instant expiry = issued.plusSeconds(300).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        String token = expiry.isAfter(Instant.now())
                ? passes.issue(sale, id, fields[5], fields[6], Integer.parseInt(fields[7]), issued, expiry) : null;
        return new Position(id, 0, false, 0, token, expiry);
    }

    record Position(UUID visitorId, long position, boolean provisional, long estimatedWaitSeconds,
                    String admissionToken, Instant expiresAt) {}
}
