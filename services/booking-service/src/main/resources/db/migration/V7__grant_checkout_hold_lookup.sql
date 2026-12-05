DO $$
BEGIN
    CREATE ROLE spotlock_booking_checkout_lookup NOLOGIN NOSUPERUSER NOBYPASSRLS;
EXCEPTION WHEN duplicate_object THEN NULL;
END $$;

GRANT spotlock_booking_checkout_lookup TO CURRENT_USER;
GRANT USAGE ON SCHEMA public TO spotlock_booking_checkout_lookup;
GRANT SELECT (id, tenant_id) ON booking_hold TO spotlock_booking_checkout_lookup;

CREATE UNIQUE INDEX booking_hold_id_idx ON booking_hold (id);

CREATE POLICY checkout_hold_lookup ON booking_hold FOR SELECT TO spotlock_booking_checkout_lookup
    USING (id = NULLIF(current_setting('spotlock.checkout_hold_id', true), '')::uuid);
