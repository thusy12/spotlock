ALTER TABLE ticket
    ADD COLUMN used_at timestamptz,
    ADD COLUMN checked_in_at timestamptz,
    ADD COLUMN door varchar(80),
    ADD COLUMN device_id uuid,
    ADD COLUMN checked_in_by text,
    ADD COLUMN scan_id uuid,
    ADD CONSTRAINT ticket_scan_once UNIQUE (tenant_id, scan_id);

CREATE INDEX ticket_manifest ON ticket (tenant_id, slot_id, order_id, position)
    WHERE status IN ('VALID', 'USED');

GRANT UPDATE (used_at, checked_in_at, door, device_id, checked_in_by, scan_id)
    ON ticket TO spotlock_order_runtime;
