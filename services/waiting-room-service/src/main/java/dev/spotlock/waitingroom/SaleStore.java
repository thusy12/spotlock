package dev.spotlock.waitingroom;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

@Repository
class SaleStore {
    // Keep the retry record and sale together until one day after opening.
    static final String SCHEDULE = "spotlock:sales:scheduled";
    private static final DefaultRedisScript<String> CREATE = new DefaultRedisScript<>("""
            local existing = redis.call('HGET', KEYS[2], 'id')
            if existing then
                if redis.call('HGET', KEYS[2], 'request') ~= ARGV[7] then return 'conflict' end
                return existing
            end
            local expiry = tonumber(ARGV[4]) + 86400000
            if expiry <= tonumber(redis.call('TIME')[1]) * 1000 then return 'expired' end
            redis.call('HSET', KEYS[1], 'tenant', ARGV[2], 'offering', ARGV[3], 'opens', ARGV[4],
                       'rate', ARGV[5], 'limit', ARGV[6])
            redis.call('PEXPIREAT', KEYS[1], expiry)
            redis.call('HSET', KEYS[2], 'id', ARGV[1], 'request', ARGV[7])
            redis.call('PEXPIREAT', KEYS[2], expiry)
            redis.call('ZADD', KEYS[3], ARGV[4], ARGV[1])
            return ARGV[1]
            """, String.class);

    private static final DefaultRedisScript<Long> EDIT = new DefaultRedisScript<>("""
            if redis.call('HGET', KEYS[1], 'tenant') ~= ARGV[1] then return 0 end
            if ARGV[2] == 'delete' then
                redis.call('UNLINK', KEYS[1], KEYS[2], KEYS[3], KEYS[4], KEYS[5])
                redis.call('ZREM', KEYS[6], ARGV[4])
                return 1
            end
            if redis.call('HLEN', KEYS[3]) > 0 then return -1 end
            redis.call('HSET', KEYS[1], 'rate', ARGV[2], 'limit', ARGV[3])
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;

    SaleStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    static List<String> keys(UUID sale) {
        String prefix = "spotlock:sale:{" + sale + "}";
        return List.of(prefix, prefix + ":queue", prefix + ":joins", prefix + ":admitted", prefix + ":window", SCHEDULE);
    }

    Sale create(UUID tenant, Sale.Settings settings, String key) {
        UUID id = UUID.randomUUID();
        long opens = settings.opensAt().toEpochMilli();
        String signature = settings.offeringId() + ":" + opens + ":" + settings.admissionRatePerMinute()
                + ":" + settings.maxPerPerson();
        String result = redis.execute(CREATE, List.of(keys(id).getFirst(), "spotlock:create-sale:" + tenant + ":" + key, SCHEDULE),
                id.toString(), tenant.toString(), settings.offeringId().toString(), Long.toString(opens),
                Integer.toString(settings.admissionRatePerMinute()), Integer.toString(settings.maxPerPerson()), signature);
        if ("conflict".equals(result)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This key already identifies another sale request.");
        }
        if ("expired".equals(result)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The sale has already expired.");
        }
        return find(tenant, UUID.fromString(result));
    }

    Sale find(UUID tenant, UUID id) {
        var fields = redis.<String, String>opsForHash().entries(keys(id).getFirst());
        if (!tenant.toString().equals(fields.get("tenant"))) {
            throw missing();
        }
        return new Sale(id, UUID.fromString(fields.get("offering")), Instant.ofEpochMilli(Long.parseLong(fields.get("opens"))),
                Integer.parseInt(fields.get("rate")), Integer.parseInt(fields.get("limit")));
    }

    void update(UUID tenant, UUID id, int rate, int limit) {
        edit(tenant, id, Integer.toString(rate), Integer.toString(limit));
    }

    void delete(UUID tenant, UUID id) {
        edit(tenant, id, "delete", "");
    }

    private void edit(UUID tenant, UUID id, String rate, String limit) {
        long result = redis.execute(EDIT, keys(id), tenant.toString(), rate, limit, id.toString());
        if (result == 0) {
            throw missing();
        }
        if (result < 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The queue has already started.");
        }
    }

    static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Sale or visitor not found.");
    }
}
