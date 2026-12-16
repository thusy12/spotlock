CREATE INDEX checkout_customer_slot_idx
    ON checkout_order (tenant_id, slot_id, lower(customer_email))
    WHERE status IN ('PENDING_PAYMENT', 'CONFIRMED');
