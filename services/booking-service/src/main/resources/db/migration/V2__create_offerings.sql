CREATE TABLE offering (
    tenant_id uuid NOT NULL,
    id uuid NOT NULL,
    venue_id uuid NOT NULL,
    type text NOT NULL CHECK (type IN ('TIMED_ENTRY', 'CLASS')),
    name text NOT NULL CHECK (length(btrim(name)) > 0),
    description text NOT NULL DEFAULT '',
    duration_minutes integer NOT NULL CHECK (duration_minutes > 0),
    capacity integer NOT NULL CHECK (capacity > 0),
    max_per_order integer NOT NULL CHECK (max_per_order BETWEEN 1 AND capacity),
    status text NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED', 'ARCHIVED')),
    price_tiers jsonb NOT NULL CHECK (jsonb_typeof(price_tiers) = 'array'),
    cancellation_policy text,
    booking_opens_at timestamptz,
    booking_closes_at timestamptz,
    waitlist_enabled boolean NOT NULL DEFAULT false,
    PRIMARY KEY (tenant_id, id),
    FOREIGN KEY (tenant_id, venue_id) REFERENCES venue (tenant_id, id),
    CHECK (booking_opens_at IS NULL OR booking_closes_at IS NULL OR booking_closes_at > booking_opens_at)
);

CREATE INDEX offering_venue_idx ON offering (tenant_id, venue_id);

ALTER TABLE offering ENABLE ROW LEVEL SECURITY;
ALTER TABLE offering FORCE ROW LEVEL SECURITY;

CREATE POLICY offering_isolation ON offering TO spotlock_booking_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);

GRANT SELECT, INSERT, UPDATE, DELETE ON offering TO spotlock_booking_runtime;
