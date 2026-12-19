CREATE TABLE waitlist_entry (
    tenant_id uuid NOT NULL,
    id uuid NOT NULL,
    slot_id uuid NOT NULL,
    email varchar(254) NOT NULL,
    quantity integer NOT NULL CHECK (quantity > 0),
    request_key varchar(128) NOT NULL,
    position_id bigint GENERATED ALWAYS AS IDENTITY,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    status text NOT NULL DEFAULT 'WAITING' CHECK (status IN ('WAITING', 'OFFERED', 'ACCEPTED', 'EXPIRED')),
    offer_token uuid,
    expires_at timestamptz,
    hold_id uuid,
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, request_key),
    FOREIGN KEY (tenant_id, slot_id) REFERENCES slot (tenant_id, id),
    FOREIGN KEY (tenant_id, hold_id) REFERENCES booking_hold (tenant_id, id),
    CHECK ((status = 'ACCEPTED') = (hold_id IS NOT NULL)),
    CHECK (status = 'WAITING' OR (offer_token IS NOT NULL AND expires_at IS NOT NULL))
);

CREATE UNIQUE INDEX waitlist_one_active ON waitlist_entry (tenant_id, slot_id, email)
    WHERE status IN ('WAITING', 'OFFERED');
CREATE INDEX waitlist_fifo ON waitlist_entry (tenant_id, slot_id, position_id) WHERE status = 'WAITING';
CREATE INDEX waitlist_due ON waitlist_entry (expires_at, tenant_id, id) WHERE status = 'OFFERED';

ALTER TABLE waitlist_entry ENABLE ROW LEVEL SECURITY;
ALTER TABLE waitlist_entry FORCE ROW LEVEL SECURITY;
CREATE POLICY waitlist_isolation ON waitlist_entry TO spotlock_booking_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);
GRANT SELECT, INSERT, UPDATE ON waitlist_entry TO spotlock_booking_runtime;
GRANT SELECT (tenant_id, id, status, expires_at) ON waitlist_entry TO spotlock_booking_scheduler;
CREATE POLICY waitlist_due_keys ON waitlist_entry FOR SELECT TO spotlock_booking_scheduler
    USING (status = 'OFFERED' AND expires_at <= statement_timestamp());
