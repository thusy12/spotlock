package dev.spotlock.booking.adapter.out.persistence;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
@Transactional
public class WebhookStore {
    private final JdbcTemplate jdbc;
    private final WebhookSender sender;
    private final ApiKeyStore plans;

    public WebhookStore(JdbcTemplate jdbc, WebhookSender sender, ApiKeyStore plans) {
        this.jdbc = jdbc;
        this.sender = sender;
        this.plans = plans;
    }

    public record Subscription(UUID id, String endpoint) {}
    public record Created(UUID id, String signingKey) {
        @Override public String toString() { return "Created[id=" + id + "]"; }
    }
    public record Delivery(UUID id, String type, String status, int attempts, boolean active) {}
    public record Key(UUID tenant, UUID id) {}
    private record Pending(UUID subscription, String url, String body, boolean allowed) {}

    public Created create(UUID tenant, UUID request, String endpoint) {
        if (!plans.plan(tenant).webhooks()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Webhooks require PRO.");
        }
        if (!sender.permits(endpoint)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use an approved HTTPS endpoint.");
        }
        var id = UUID.randomUUID();
        int count = jdbc.update("""
                INSERT INTO webhook_subscription (tenant_id,id,request_key,endpoint)
                VALUES (?,?,?,?) ON CONFLICT DO NOTHING
                """, tenant, id, request, endpoint);
        if (count == 1) {
            return new Created(id, sender.signingKey(tenant, id));
        }
        return jdbc.query("""
                SELECT id FROM webhook_subscription WHERE tenant_id=? AND request_key=? AND endpoint=?
                """, (rs, i) -> new Created(rs.getObject(1, UUID.class), null), tenant, request, endpoint)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
    }

    public List<Subscription> list(UUID tenant) {
        scope(tenant);
        return jdbc.query("SELECT id,endpoint FROM webhook_subscription WHERE tenant_id=? AND active ORDER BY created_at",
                (rs, i) -> new Subscription(rs.getObject(1, UUID.class), rs.getString(2)), tenant);
    }

    public void remove(UUID tenant, UUID id) {
        scope(tenant);
        if (jdbc.update("UPDATE webhook_subscription SET active=false WHERE tenant_id=? AND id=?", tenant, id) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        jdbc.update("""
                UPDATE webhook_delivery SET status='FAILED' WHERE tenant_id=? AND subscription_id=? AND status='PENDING'
                """, tenant, id);
    }

    public List<Delivery> history(UUID tenant) {
        scope(tenant);
        return jdbc.query("""
                SELECT d.id,d.body::jsonb->>'type',d.status,d.attempts,s.active
                FROM webhook_delivery d JOIN webhook_subscription s
                 ON d.tenant_id=s.tenant_id AND d.subscription_id=s.id
                WHERE d.tenant_id=? ORDER BY d.deadline DESC,d.id LIMIT 50
                """, (rs, i) -> new Delivery(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getInt(4), rs.getBoolean(5)), tenant);
    }

    public void replay(UUID tenant, UUID id, UUID request) {
        if (!plans.plan(tenant).webhooks()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT FROM webhook_delivery WHERE tenant_id=? AND id=? AND replay_key=?)
                """, Boolean.class, tenant, id, request))) {
            return;
        }
        int changed = jdbc.update("""
                UPDATE webhook_delivery d SET replay_key=?,status='PENDING',attempts=0,next_attempt=now(),
                    deadline=now()+interval '24 hours'
                FROM webhook_subscription s WHERE d.tenant_id=? AND d.id=? AND d.status='FAILED'
                AND s.tenant_id=d.tenant_id AND s.id=d.subscription_id AND s.active
                AND NOT EXISTS (SELECT FROM webhook_delivery WHERE tenant_id=? AND replay_key=?)
                """, request, tenant, id, tenant, request);
        if (changed == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    public void enqueue(UUID tenant, UUID event, Instant occurred, String body) {
        scope(tenant);
        jdbc.update("""
                INSERT INTO webhook_delivery (tenant_id,id,subscription_id,event_id,body)
                SELECT s.tenant_id,gen_random_uuid(),s.id,?,?
                FROM webhook_subscription s JOIN tenant t ON t.id=s.tenant_id
                WHERE s.tenant_id=? AND s.active AND t.plan='PRO' AND s.created_at<=?
                ON CONFLICT DO NOTHING
                """, event, body, tenant, java.sql.Timestamp.from(occurred));
    }

    public List<Key> due() {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_scheduler");
        return jdbc.query("""
                SELECT tenant_id,id FROM webhook_delivery WHERE status='PENDING' AND next_attempt<=now()
                ORDER BY next_attempt LIMIT 10
                """, (rs, i) -> new Key(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)));
    }

    public void deliver(Key key) {
        scope(key.tenant());
        var row = jdbc.query("""
                SELECT s.id,s.endpoint,d.body,s.active AND t.plan='PRO' AND d.deadline>clock_timestamp()
                FROM webhook_delivery d JOIN webhook_subscription s
                  ON d.tenant_id=s.tenant_id AND d.subscription_id=s.id JOIN tenant t ON t.id=d.tenant_id
                WHERE d.tenant_id=? AND d.id=? AND d.status='PENDING' AND d.next_attempt<=now()
                FOR UPDATE OF d SKIP LOCKED
                """, (rs, i) -> new Pending(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getBoolean(4)), key.tenant(), key.id()).stream().findFirst();
        if (row.isEmpty()) {
            return;
        }
        var task = row.get();
        boolean sent = task.allowed() && sender.send(key.tenant(), task.subscription(), task.url(), task.body());
        jdbc.update("""
                UPDATE webhook_delivery SET attempts=attempts+1,
                    status=CASE WHEN ? THEN 'SENT' WHEN ? AND deadline>clock_timestamp() THEN 'PENDING' ELSE 'FAILED' END,
                    next_attempt=least(deadline,clock_timestamp()+interval '10 seconds' * power(2,least(attempts,8)))
                WHERE tenant_id=? AND id=?
                """, sent, task.allowed(), key.tenant(), key.id());
    }

    private void scope(UUID tenant) {
        jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenant.toString());
    }
}
