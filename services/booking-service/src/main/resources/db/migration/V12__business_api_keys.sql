CREATE TABLE business_api_key (
    tenant_id uuid NOT NULL REFERENCES tenant (id),
    id uuid NOT NULL,
    request_key uuid NOT NULL,
    token_hash text NOT NULL UNIQUE CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    scopes text[] NOT NULL CHECK (cardinality(scopes) > 0
        AND scopes <@ ARRAY['sessions:read', 'waitlist:read']),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    revoked_at timestamptz,
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, request_key)
);

ALTER TABLE business_api_key ENABLE ROW LEVEL SECURITY;
ALTER TABLE business_api_key FORCE ROW LEVEL SECURITY;
CREATE POLICY key_management ON business_api_key TO spotlock_booking_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);

-- Before authentication only the active row matching the presented digest is visible.
CREATE POLICY key_lookup ON business_api_key FOR SELECT TO spotlock_booking_runtime
    USING (revoked_at IS NULL AND token_hash = current_setting('spotlock.key_hash', true));
GRANT SELECT, INSERT, UPDATE (revoked_at) ON business_api_key TO spotlock_booking_runtime;
