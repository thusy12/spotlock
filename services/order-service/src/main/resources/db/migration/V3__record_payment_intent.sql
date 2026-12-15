ALTER TABLE checkout_order ADD COLUMN payment_intent_id text UNIQUE;

GRANT SELECT (id, tenant_id, hold_expires_at, status, customer_name, customer_email, customer_phone,
              currency, subtotal, fees, total, tier_snapshot, payment_intent_id)
    ON checkout_order TO spotlock_order_runtime;
GRANT UPDATE (payment_intent_id, status) ON checkout_order TO spotlock_order_runtime;

CREATE POLICY checkout_order_payment_update ON checkout_order FOR UPDATE TO spotlock_order_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);
