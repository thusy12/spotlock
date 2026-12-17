ALTER TABLE checkout_order
    ADD COLUMN cancellation_policy text,
    ADD COLUMN cancelled_at timestamptz,
    ADD COLUMN cancellation_refund numeric CHECK (cancellation_refund BETWEEN 0 AND total);

GRANT SELECT (cancellation_policy, cancelled_at, cancellation_refund),
      UPDATE (cancelled_at, cancellation_refund) ON checkout_order TO spotlock_order_runtime;
GRANT UPDATE (status) ON ticket TO spotlock_order_runtime;
