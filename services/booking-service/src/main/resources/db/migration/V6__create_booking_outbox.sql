DO $$
BEGIN
    CREATE ROLE spotlock_booking_publisher NOLOGIN NOSUPERUSER NOBYPASSRLS;
EXCEPTION
    WHEN duplicate_object THEN NULL;
END
$$;

GRANT spotlock_booking_publisher TO CURRENT_USER;
GRANT USAGE ON SCHEMA public TO spotlock_booking_publisher;

CREATE TABLE booking_outbox (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id uuid NOT NULL UNIQUE,
    tenant_id uuid NOT NULL REFERENCES tenant (id),
    topic text NOT NULL,
    message_key text NOT NULL,
    body jsonb NOT NULL,
    published_at timestamptz
);

CREATE INDEX booking_outbox_pending_idx ON booking_outbox (id) WHERE published_at IS NULL;

ALTER TABLE booking_outbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE booking_outbox FORCE ROW LEVEL SECURITY;

CREATE POLICY booking_outbox_insert ON booking_outbox FOR INSERT TO spotlock_booking_runtime
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);

CREATE POLICY booking_outbox_read ON booking_outbox FOR SELECT TO spotlock_booking_publisher USING (true);
CREATE POLICY booking_outbox_publish ON booking_outbox FOR UPDATE TO spotlock_booking_publisher USING (true);

GRANT INSERT ON booking_outbox TO spotlock_booking_runtime;
GRANT USAGE ON SEQUENCE booking_outbox_id_seq TO spotlock_booking_runtime;
GRANT SELECT ON booking_outbox TO spotlock_booking_publisher;
GRANT UPDATE (published_at) ON booking_outbox TO spotlock_booking_publisher;
