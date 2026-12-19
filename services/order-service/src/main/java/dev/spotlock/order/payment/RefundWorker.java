package dev.spotlock.order.payment;

import java.util.UUID;

import dev.spotlock.order.messaging.OrderEvents;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RefundWorker {
    private final JdbcTemplate jdbc;
    private final PaymentGateway gateway;
    private final boolean enabled;
    private final OrderEvents events;

    RefundWorker(JdbcTemplate jdbc, PaymentGateway gateway, OrderEvents events,
                 @Value("${spotlock.outbox.enabled:true}") boolean enabled) {
        this.jdbc = jdbc;
        this.events = events;
        this.gateway = gateway;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "PT1S")
    @Transactional
    public void poll() {
        if (enabled) {
            processOne();
        }
    }

    @Transactional
    public void processOne() {
        jdbc.execute("SET LOCAL ROLE spotlock_order_publisher");
        var due = jdbc.query("""
                SELECT tenant_id, order_id FROM refund_request
                WHERE completed_at IS NULL AND retry_at <= statement_timestamp()
                ORDER BY retry_at LIMIT 1
                """, (row, index) -> new Key(row.getObject(1, UUID.class), row.getObject(2, UUID.class)));
        if (due.isEmpty()) {
            return;
        }
        var key = due.getFirst();
        jdbc.execute("SET LOCAL ROLE spotlock_order_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, key.tenant().toString());
        var requests = jdbc.query("""
                SELECT intent_id, amount, currency, refund_id FROM refund_request
                WHERE tenant_id = ? AND order_id = ? AND completed_at IS NULL AND retry_at <= clock_timestamp()
                FOR UPDATE SKIP LOCKED
                """, (row, index) -> new Request(row.getString(1), row.getLong(2), row.getString(3),
                row.getString(4)), key.tenant(), key.order());
        if (requests.isEmpty()) {
            return;
        }
        var request = requests.getFirst();
        try {
            var result = gateway.refund(key.order(), request.intent(), request.amount(), request.currency(),
                    request.refundId());
            jdbc.update("""
                    UPDATE refund_request SET refund_id = ?, retry_at = clock_timestamp() + interval '1 minute',
                        completed_at = CASE WHEN ? THEN clock_timestamp() END
                    WHERE tenant_id = ? AND order_id = ?
                    """, result.id(), result.succeeded(), key.tenant(), key.order());
            if (!result.succeeded()) {
                return;
            }
            if (jdbc.update("""
                    UPDATE checkout_order SET status = CASE WHEN status = 'CANCELLED' THEN status ELSE 'REFUNDED' END
                    WHERE tenant_id = ? AND id = ? AND status IN ('FAILED', 'EXPIRED', 'CANCELLED')
                    """, key.tenant(), key.order()) != 1) {
                throw new IllegalStateException("Unexpected order state during refund");
            }
            events.refunded(key.tenant(), key.order());
        } catch (PaymentGateway.Unavailable unavailable) {
            jdbc.update("""
                    UPDATE refund_request SET retry_at = clock_timestamp() + interval '1 minute'
                    WHERE tenant_id = ? AND order_id = ?
                    """, key.tenant(), key.order());
            org.slf4j.LoggerFactory.getLogger(RefundWorker.class).warn("Refund pending for order {}", key.order());
        }
    }

    private record Key(UUID tenant, UUID order) {}
    private record Request(String intent, long amount, String currency, String refundId) {}
}
