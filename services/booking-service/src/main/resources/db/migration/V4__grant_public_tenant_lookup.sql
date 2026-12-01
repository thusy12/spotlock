DO $$
BEGIN
    CREATE ROLE spotlock_booking_public_lookup NOLOGIN NOSUPERUSER NOBYPASSRLS;
EXCEPTION
    WHEN duplicate_object THEN NULL;
END
$$;

GRANT spotlock_booking_public_lookup TO CURRENT_USER;
GRANT USAGE ON SCHEMA public TO spotlock_booking_public_lookup;
GRANT SELECT (id, slug, status) ON tenant TO spotlock_booking_public_lookup;

CREATE POLICY public_tenant_lookup ON tenant FOR SELECT TO spotlock_booking_public_lookup
    USING (status = 'ACTIVE');
