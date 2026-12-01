CREATE TABLE booking_hold (
    tenant_id uuid NOT NULL,
    id uuid NOT NULL,
    slot_id uuid NOT NULL,
    quantity integer NOT NULL CHECK (quantity > 0),
    idempotency_key varchar(128) NOT NULL,
    expires_at timestamptz NOT NULL,
    status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'CONVERTED', 'EXPIRED', 'RELEASED')),
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, idempotency_key),
    FOREIGN KEY (tenant_id, slot_id) REFERENCES slot (tenant_id, id)
);

ALTER TABLE booking_hold ENABLE ROW LEVEL SECURITY;
ALTER TABLE booking_hold FORCE ROW LEVEL SECURITY;

CREATE POLICY hold_isolation ON booking_hold TO spotlock_booking_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);

GRANT SELECT, INSERT ON booking_hold TO spotlock_booking_runtime;
