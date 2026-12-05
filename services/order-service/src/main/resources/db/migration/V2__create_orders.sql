DO $$
BEGIN
    CREATE ROLE spotlock_order_runtime NOLOGIN NOSUPERUSER NOBYPASSRLS;
EXCEPTION WHEN duplicate_object THEN NULL;
END $$;

GRANT spotlock_order_runtime TO CURRENT_USER;
GRANT USAGE ON SCHEMA public TO spotlock_order_runtime;

CREATE TABLE checkout_order (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    hold_id uuid NOT NULL UNIQUE,
    slot_id uuid NOT NULL,
    hold_expires_at timestamptz NOT NULL,
    status text NOT NULL CHECK (status IN ('PENDING_PAYMENT', 'CONFIRMED', 'FAILED', 'EXPIRED', 'CANCELLED', 'REFUNDED')),
    customer_name text NOT NULL,
    customer_email text NOT NULL,
    customer_phone text,
    currency varchar(3) NOT NULL,
    subtotal numeric NOT NULL CHECK (subtotal >= 0),
    fees numeric NOT NULL CHECK (fees >= 0),
    total numeric NOT NULL CHECK (total = subtotal + fees),
    tier_snapshot jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

ALTER TABLE checkout_order ENABLE ROW LEVEL SECURITY;
ALTER TABLE checkout_order FORCE ROW LEVEL SECURITY;

CREATE POLICY checkout_order_insert ON checkout_order FOR INSERT TO spotlock_order_runtime
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);

CREATE POLICY checkout_order_conflict_lookup ON checkout_order FOR SELECT TO spotlock_order_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);

GRANT INSERT ON checkout_order TO spotlock_order_runtime;
-- ON CONFLICT references the unique hold column.
GRANT SELECT (hold_id) ON checkout_order TO spotlock_order_runtime;
