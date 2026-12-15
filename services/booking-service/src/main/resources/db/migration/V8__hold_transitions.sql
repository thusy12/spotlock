GRANT UPDATE (status) ON booking_hold TO spotlock_booking_runtime;

-- The scheduler can discover due keys only. The runtime role rechecks each hold in tenant scope.
GRANT SELECT (tenant_id, id, status, expires_at) ON booking_hold TO spotlock_booking_scheduler;
CREATE POLICY expired_hold_discovery ON booking_hold FOR SELECT TO spotlock_booking_scheduler
    USING (status = 'ACTIVE' AND expires_at <= statement_timestamp());

CREATE INDEX active_hold_expiry_idx ON booking_hold (expires_at, tenant_id, id)
    WHERE status = 'ACTIVE';

CREATE TABLE processed_order_event (
    tenant_id uuid NOT NULL REFERENCES tenant (id),
    event_id uuid NOT NULL,
    processed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id, event_id)
);
ALTER TABLE processed_order_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE processed_order_event FORCE ROW LEVEL SECURITY;
CREATE POLICY order_event_isolation ON processed_order_event FOR INSERT TO spotlock_booking_runtime
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);
GRANT INSERT ON processed_order_event TO spotlock_booking_runtime;
