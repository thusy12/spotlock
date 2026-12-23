-- Read-only NFR-1 check. Run after every load test as the database owner:
--   psql -v ON_ERROR_STOP=1 -d <test_database> -f load-tests/reconcile.sql
-- Counters must match the holds behind them, no slot may exceed its capacity and
-- no seat may have two live holds. One statement gives one consistent snapshot.
\if :{?tenant}
\else
\set tenant load-demo
\endif

CREATE TEMP TABLE reconciliation AS
SELECT o.name AS offering, s.id AS slot_id, s.capacity, s.held, s.sold,
       COALESCE(h.active, 0) AS active_holds, COALESCE(h.converted, 0) AS converted_holds,
       COALESCE(h.expired, 0) AS expired_holds,
       s.held + s.sold > s.capacity
           OR COALESCE(h.active, 0) + COALESCE(h.converted, 0) > s.capacity AS oversold,
       s.held <> COALESCE(h.active, 0) OR s.sold <> COALESCE(h.converted, 0) AS mismatched,
       COALESCE(h.seats, 0) <> COALESCE(h.distinct_seats, 0) AS duplicate_seat
FROM slot s
JOIN tenant t ON t.id = s.tenant_id AND t.slug = :'tenant'
JOIN offering o ON o.tenant_id = s.tenant_id AND o.id = s.offering_id
LEFT JOIN LATERAL (
    SELECT sum(quantity) FILTER (WHERE status = 'ACTIVE') AS active,
           sum(quantity) FILTER (WHERE status = 'CONVERTED') AS converted,
           sum(quantity) FILTER (WHERE status = 'EXPIRED') AS expired,
           count(seat_id) FILTER (WHERE status IN ('ACTIVE', 'CONVERTED')) AS seats,
           count(DISTINCT seat_id) FILTER (WHERE status IN ('ACTIVE', 'CONVERTED')) AS distinct_seats
    FROM booking_hold WHERE tenant_id = s.tenant_id AND slot_id = s.id
) h ON true;

SELECT * FROM reconciliation ORDER BY offering, slot_id;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM reconciliation) THEN
        RAISE EXCEPTION 'No slots found for this business';
    END IF;
    IF EXISTS (SELECT 1 FROM reconciliation WHERE oversold OR mismatched OR duplicate_seat) THEN
        RAISE EXCEPTION 'Inventory reconciliation failed';
    END IF;
    RAISE NOTICE 'Inventory reconciles';
END $$;
