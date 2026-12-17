-- Older orders have no schedule snapshot and must not trigger retrospective mail.
ALTER TABLE checkout_order
    ADD COLUMN starts_at timestamptz,
    ADD COLUMN ends_at timestamptz,
    ADD COLUMN confirmation_sent_at timestamptz,
    ADD CONSTRAINT valid_order_schedule CHECK (
        (starts_at IS NULL AND ends_at IS NULL) OR
        (starts_at IS NOT NULL AND ends_at IS NOT NULL AND ends_at > starts_at)
    );

GRANT SELECT (starts_at, ends_at, confirmation_sent_at), UPDATE (confirmation_sent_at)
    ON checkout_order TO spotlock_order_runtime;
