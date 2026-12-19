CREATE TABLE staff_cancellation_audit (
    tenant_id uuid NOT NULL,
    order_id uuid NOT NULL,
    actor text NOT NULL CHECK (char_length(btrim(actor)) > 0),
    refund_choice text NOT NULL CHECK (refund_choice IN ('POLICY', 'FULL')),
    refund numeric NOT NULL CHECK (refund >= 0),
    currency varchar(3) NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id, order_id),
    FOREIGN KEY (tenant_id, order_id) REFERENCES checkout_order (tenant_id, id)
);

ALTER TABLE staff_cancellation_audit ENABLE ROW LEVEL SECURITY;
ALTER TABLE staff_cancellation_audit FORCE ROW LEVEL SECURITY;
CREATE POLICY staff_cancellation_insert ON staff_cancellation_audit FOR INSERT TO spotlock_order_runtime
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);
GRANT INSERT ON staff_cancellation_audit TO spotlock_order_runtime;
