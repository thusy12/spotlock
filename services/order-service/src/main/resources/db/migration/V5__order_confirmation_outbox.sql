GRANT SELECT (slot_id) ON checkout_order TO spotlock_order_runtime;
GRANT INSERT ON order_outbox TO spotlock_order_runtime;
GRANT USAGE ON SEQUENCE order_outbox_id_seq TO spotlock_order_runtime;
CREATE POLICY order_event_insert ON order_outbox FOR INSERT TO spotlock_order_runtime
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);

DO $$
BEGIN
    CREATE ROLE spotlock_order_publisher NOLOGIN NOSUPERUSER NOBYPASSRLS;
EXCEPTION WHEN duplicate_object THEN NULL;
END $$;
GRANT spotlock_order_publisher TO CURRENT_USER;
GRANT USAGE ON SCHEMA public TO spotlock_order_publisher;
GRANT SELECT, UPDATE (published_at) ON order_outbox TO spotlock_order_publisher;
CREATE POLICY order_event_read ON order_outbox FOR SELECT TO spotlock_order_publisher USING (true);
CREATE POLICY order_event_publish ON order_outbox FOR UPDATE TO spotlock_order_publisher USING (true);
