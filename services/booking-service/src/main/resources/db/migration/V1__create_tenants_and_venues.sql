-- Flyway runs as the database owner. Booking queries will use this restricted role.
DO $$
BEGIN
    CREATE ROLE spotlock_booking_runtime NOLOGIN NOSUPERUSER NOBYPASSRLS;
EXCEPTION
    WHEN duplicate_object THEN NULL;
END
$$;

GRANT spotlock_booking_runtime TO CURRENT_USER;
GRANT USAGE ON SCHEMA public TO spotlock_booking_runtime;

CREATE TABLE tenant (
    id uuid PRIMARY KEY,
    slug text NOT NULL UNIQUE CHECK (slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    name text NOT NULL CHECK (length(btrim(name)) > 0),
    country varchar(2) NOT NULL CHECK (country ~ '^[A-Z]{2}$'),
    currency varchar(3) NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    time_zone text NOT NULL,
    plan text NOT NULL DEFAULT 'FREE' CHECK (plan IN ('FREE', 'PRO')),
    status text NOT NULL DEFAULT 'ACTIVE'
);

CREATE TABLE venue (
    tenant_id uuid NOT NULL REFERENCES tenant (id),
    id uuid NOT NULL,
    name text NOT NULL CHECK (length(btrim(name)) > 0),
    address text NOT NULL CHECK (length(btrim(address)) > 0),
    time_zone text NOT NULL,
    PRIMARY KEY (tenant_id, id)
);

ALTER TABLE tenant ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant FORCE ROW LEVEL SECURITY;
ALTER TABLE venue ENABLE ROW LEVEL SECURITY;
ALTER TABLE venue FORCE ROW LEVEL SECURITY;

CREATE POLICY tenant_isolation ON tenant TO spotlock_booking_runtime
    USING (id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid)
    WITH CHECK (id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);

CREATE POLICY venue_isolation ON venue TO spotlock_booking_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);

GRANT SELECT, INSERT, UPDATE ON tenant TO spotlock_booking_runtime;
GRANT SELECT, INSERT, UPDATE, DELETE ON venue TO spotlock_booking_runtime;
