ALTER TABLE waitlist_entry ADD COLUMN approved_rank integer CHECK (approved_rank > 0);

CREATE INDEX waitlist_offer_priority ON waitlist_entry (tenant_id, slot_id, approved_rank, position_id)
    WHERE status = 'WAITING';

CREATE TABLE suggestion_audit (
    tenant_id uuid NOT NULL,
    id uuid NOT NULL,
    slot_id uuid NOT NULL,
    actor text NOT NULL,
    model_version text NOT NULL,
    input_hash text NOT NULL CHECK (input_hash ~ '^[0-9a-f]{64}$'),
    proposal jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    applied_at timestamptz,
    request_key uuid,
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, request_key)
);
ALTER TABLE suggestion_audit ENABLE ROW LEVEL SECURITY;
ALTER TABLE suggestion_audit FORCE ROW LEVEL SECURITY;
CREATE POLICY suggestion_tenant ON suggestion_audit TO spotlock_booking_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);
GRANT SELECT, INSERT, UPDATE (applied_at, request_key) ON suggestion_audit TO spotlock_booking_runtime;
