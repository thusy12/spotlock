CREATE TABLE prediction_audit (
    tenant_id uuid NOT NULL,
    id uuid NOT NULL,
    order_id uuid NOT NULL,
    slot_id uuid NOT NULL,
    requested_by text NOT NULL,
    model text NOT NULL,
    model_version text NOT NULL,
    training_source text NOT NULL CHECK (training_source IN ('SYNTHETIC', 'TENANT')),
    input_hash text NOT NULL CHECK (input_hash ~ '^[0-9a-f]{64}$'),
    probability double precision NOT NULL CHECK (probability BETWEEN 0 AND 1),
    reasons jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    decision text CHECK (decision IN ('USEFUL', 'DISMISSED')),
    decision_key uuid,
    decided_at timestamptz,
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, decision_key)
);
CREATE INDEX prediction_history ON prediction_audit (tenant_id, order_id, created_at);
ALTER TABLE prediction_audit ENABLE ROW LEVEL SECURITY;
ALTER TABLE prediction_audit FORCE ROW LEVEL SECURITY;
CREATE POLICY prediction_tenant ON prediction_audit TO spotlock_ai_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);
GRANT SELECT, INSERT, UPDATE (decision, decision_key, decided_at) ON prediction_audit TO spotlock_ai_runtime;
