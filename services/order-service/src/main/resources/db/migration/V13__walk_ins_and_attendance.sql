ALTER TABLE checkout_order
    ADD COLUMN offline_method text CHECK (offline_method IN ('CASH', 'CARD_PRESENT')),
    ADD COLUMN recorded_by text,
    ADD COLUMN walk_in_key uuid,
    ADD COLUMN reminder_requested_at timestamptz,
    ADD COLUMN reminder_sent_at timestamptz,
    ADD COLUMN attendance_confirmed_at timestamptz,
    ADD CONSTRAINT walk_in_once UNIQUE (tenant_id, walk_in_key),
    ADD CONSTRAINT walk_in_payment CHECK (
        (offline_method IS NULL AND recorded_by IS NULL AND walk_in_key IS NULL)
        OR (offline_method IS NOT NULL AND recorded_by IS NOT NULL AND walk_in_key IS NOT NULL
            AND payment_intent_id IS NULL AND status <> 'PENDING_PAYMENT'));

GRANT SELECT (offline_method, recorded_by, walk_in_key, reminder_requested_at, reminder_sent_at, attendance_confirmed_at),
      UPDATE (reminder_requested_at, reminder_sent_at, attendance_confirmed_at)
    ON checkout_order TO spotlock_order_runtime;
