CREATE TABLE assistant_audit (
    tenant_id uuid NOT NULL,
    request_key uuid NOT NULL,
    actor text NOT NULL,
    model text NOT NULL,
    input_hash text NOT NULL CHECK (input_hash ~ '^[0-9a-f]{64}$'),
    draft text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id, request_key)
);
ALTER TABLE assistant_audit ENABLE ROW LEVEL SECURITY;
ALTER TABLE assistant_audit FORCE ROW LEVEL SECURITY;
CREATE POLICY assistant_tenant ON assistant_audit TO spotlock_ai_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);
GRANT SELECT, INSERT ON assistant_audit TO spotlock_ai_runtime;
