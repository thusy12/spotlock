DO $$
BEGIN
    CREATE ROLE spotlock_booking_scheduler NOLOGIN NOSUPERUSER NOBYPASSRLS;
EXCEPTION
    WHEN duplicate_object THEN NULL;
END
$$;

GRANT spotlock_booking_scheduler TO CURRENT_USER;
GRANT USAGE ON SCHEMA public TO spotlock_booking_scheduler;

CREATE TABLE offering_schedule (
    tenant_id uuid NOT NULL,
    offering_id uuid NOT NULL,
    definition jsonb NOT NULL,
    refresh_after timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, offering_id),
    FOREIGN KEY (tenant_id, offering_id) REFERENCES offering (tenant_id, id) ON DELETE CASCADE
);

CREATE INDEX offering_schedule_refresh_idx ON offering_schedule (refresh_after, tenant_id, offering_id);

CREATE TABLE slot (
    tenant_id uuid NOT NULL,
    id uuid NOT NULL,
    offering_id uuid NOT NULL,
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL CHECK (ends_at > starts_at),
    capacity integer NOT NULL CHECK (capacity > 0),
    sold integer NOT NULL DEFAULT 0 CHECK (sold >= 0),
    held integer NOT NULL DEFAULT 0 CHECK (held >= 0),
    status text NOT NULL CHECK (status IN ('OPEN', 'CLOSED', 'CANCELLED')),
    version bigint NOT NULL DEFAULT 0,
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, offering_id, starts_at),
    FOREIGN KEY (tenant_id, offering_id) REFERENCES offering (tenant_id, id) ON DELETE CASCADE,
    CHECK (sold + held <= capacity)
);

ALTER TABLE offering_schedule ENABLE ROW LEVEL SECURITY;
ALTER TABLE offering_schedule FORCE ROW LEVEL SECURITY;
ALTER TABLE slot ENABLE ROW LEVEL SECURITY;
ALTER TABLE slot FORCE ROW LEVEL SECURITY;

CREATE POLICY schedule_isolation ON offering_schedule TO spotlock_booking_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);

CREATE POLICY scheduler_discovery ON offering_schedule FOR SELECT TO spotlock_booking_scheduler USING (true);

CREATE POLICY slot_isolation ON slot TO spotlock_booking_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);

GRANT SELECT, INSERT, UPDATE ON offering_schedule TO spotlock_booking_runtime;
GRANT SELECT (tenant_id, offering_id, refresh_after) ON offering_schedule TO spotlock_booking_scheduler;
GRANT SELECT, INSERT, UPDATE, DELETE ON slot TO spotlock_booking_runtime;
