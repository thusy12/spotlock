ALTER TABLE checkout_order
    ADD COLUMN cancellation_sent_at timestamptz,
    ADD COLUMN refund_sent_at timestamptz;

GRANT SELECT (cancellation_sent_at, refund_sent_at), UPDATE (cancellation_sent_at, refund_sent_at)
    ON checkout_order TO spotlock_order_runtime;
