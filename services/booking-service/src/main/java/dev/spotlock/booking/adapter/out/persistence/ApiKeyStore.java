package dev.spotlock.booking.adapter.out.persistence;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
public class ApiKeyStore {
    public static final String SESSIONS = "sessions:read";
    public static final String WAITLIST = "waitlist:read";
    private static final Set<String> ALLOWED = Set.of(SESSIONS, WAITLIST, "risks:read");
    private static final Pattern TOKEN = Pattern.compile("slk_[0-9a-f]{64}");
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate jdbc;

    private final int freeLimit;
    private final int proLimit;

    public ApiKeyStore(JdbcTemplate jdbc, @Value("${spotlock.plan.free-keys:3}") int freeLimit,
                       @Value("${spotlock.plan.pro-keys:25}") int proLimit) {
        this.jdbc = jdbc;
        this.freeLimit = freeLimit;
        this.proLimit = proLimit;
    }

    public record Plan(String name, int activeKeys, int keyLimit, boolean webhooks) {}

    @Transactional
    public Plan plan(UUID tenant) {
        scope(tenant);
        var name = jdbc.query("SELECT plan FROM tenant WHERE id=? FOR UPDATE", (rs, i) -> rs.getString(1), tenant)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        int active = jdbc.queryForObject("SELECT count(*) FROM business_api_key WHERE tenant_id=? AND revoked_at IS NULL",
                Integer.class, tenant);
        boolean pro = "PRO".equals(name);
        return new Plan(name, active, pro ? proLimit : freeLimit, pro);
    }

    public record Access(UUID tenantId, Set<String> scopes) {}
    public record Summary(UUID id, Set<String> scopes, Instant createdAt, Instant revokedAt) {}
    public record Issued(UUID id, String token) {
        @Override public String toString() {
            return "Issued[id=" + id + "]";
        }
    }

    @Transactional
    public Issued issue(UUID tenant, UUID request, Set<String> scopes) {
        if (scopes == null || scopes.isEmpty() || scopes.stream().anyMatch(s -> s == null || !ALLOWED.contains(s))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose valid read scopes.");
        }
        var plan = plan(tenant);
        if (plan.activeKeys() >= plan.keyLimit() && !Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT FROM business_api_key WHERE tenant_id=? AND request_key=?)",
                Boolean.class, tenant, request))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Active API key limit reached.");
        }
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        var token = "slk_" + HexFormat.of().formatHex(bytes);
        var id = UUID.randomUUID();
        int inserted = jdbc.update("""
                INSERT INTO business_api_key (tenant_id, id, request_key, token_hash, scopes)
                VALUES (?, ?, ?, ?, ?::text[]) ON CONFLICT (tenant_id, request_key) DO NOTHING
                """, tenant, id, request, digest(token), scopes.toArray(String[]::new));
        if (inserted == 1) {
            return new Issued(id, token);
        }
        return jdbc.queryForObject("""
                SELECT id, scopes FROM business_api_key WHERE tenant_id = ? AND request_key = ?
                """, (row, index) -> {
            if (!scopes.equals(Set.of((String[]) row.getArray("scopes").getArray()))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT);
            }
            return new Issued(row.getObject("id", UUID.class), null);
        }, tenant, request);
    }

    @Transactional(readOnly = true)
    public List<Summary> list(UUID tenant) {
        scope(tenant);
        return jdbc.query("""
                SELECT id, scopes, created_at, revoked_at FROM business_api_key
                WHERE tenant_id = ? ORDER BY created_at DESC
                """, (row, index) -> {
            var revoked = row.getTimestamp("revoked_at");
            return new Summary(row.getObject("id", UUID.class), Set.of((String[]) row.getArray("scopes").getArray()),
                    row.getTimestamp("created_at").toInstant(), revoked == null ? null : revoked.toInstant());
        }, tenant);
    }

    @Transactional
    public void revoke(UUID tenant, UUID id) {
        scope(tenant);
        if (jdbc.update("""
                UPDATE business_api_key SET revoked_at = COALESCE(revoked_at, clock_timestamp())
                WHERE tenant_id = ? AND id = ?
                """, tenant, id) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    @Transactional(readOnly = true)
    public Optional<Access> authenticate(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) {
            return Optional.empty();
        }
        var hash = digest(token);
        jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.key_hash', ?, true)", String.class, hash);
        return jdbc.query("""
                SELECT tenant_id, scopes FROM business_api_key WHERE token_hash = ? AND revoked_at IS NULL
                """, (row, index) -> new Access(row.getObject("tenant_id", UUID.class),
                Set.of((String[]) row.getArray("scopes").getArray())), hash).stream().findFirst();
    }

    private void scope(UUID tenant) {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenant.toString());
    }

    private static String digest(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
