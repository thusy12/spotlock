CREATE TABLE processed_stripe_event (
    event_id text PRIMARY KEY,
    processed_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

-- Resolve the tenant only for the exact signed intent/order pair, before switching to tenant scope.
DO $$
BEGIN
    CREATE ROLE spotlock_payment_lookup NOLOGIN NOSUPERUSER NOBYPASSRLS;
EXCEPTION WHEN duplicate_object THEN NULL;
END $$;
GRANT spotlock_payment_lookup TO CURRENT_USER;
GRANT USAGE ON SCHEMA public TO spotlock_payment_lookup;
GRANT SELECT (id, payment_intent_id, tenant_id) ON checkout_order TO spotlock_payment_lookup;
CREATE POLICY signed_payment_lookup ON checkout_order FOR SELECT TO spotlock_payment_lookup
    USING (payment_intent_id = current_setting('spotlock.intent_id', true)
       AND id = NULLIF(current_setting('spotlock.order_id', true), '')::uuid);
