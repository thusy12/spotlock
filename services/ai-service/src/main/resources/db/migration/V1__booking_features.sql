DO $$
BEGIN
    CREATE ROLE spotlock_ai_runtime NOLOGIN NOSUPERUSER NOBYPASSRLS;
EXCEPTION WHEN duplicate_object THEN NULL;
END $$;

GRANT spotlock_ai_runtime TO CURRENT_USER;
GRANT USAGE ON SCHEMA public TO spotlock_ai_runtime;

-- Retain only the facts used for features. Events from different topics may arrive in any order.
CREATE TABLE feature_event (
    tenant_id uuid NOT NULL,
    event_id uuid NOT NULL,
    kind text NOT NULL,
    subject_id uuid NOT NULL,
    slot_id uuid NOT NULL,
    hold_id uuid,
    order_id uuid,
    quantity integer NOT NULL CHECK (quantity > 0),
    occurred_at timestamptz NOT NULL,
    starts_at timestamptz,
    ends_at timestamptz,
    PRIMARY KEY (tenant_id, event_id),
    UNIQUE (tenant_id, kind, subject_id)
);
CREATE INDEX feature_slot ON feature_event (tenant_id, slot_id, kind);
CREATE INDEX feature_order ON feature_event (tenant_id, order_id, kind);

ALTER TABLE feature_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE feature_event FORCE ROW LEVEL SECURITY;
CREATE POLICY feature_tenant ON feature_event TO spotlock_ai_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);
GRANT SELECT, INSERT ON feature_event TO spotlock_ai_runtime;

CREATE VIEW booking_features WITH (security_invoker = true) AS
SELECT o.tenant_id, o.order_id, o.slot_id, o.quantity, o.occurred_at AS confirmed_at,
       o.starts_at, o.ends_at,
       extract(epoch FROM o.occurred_at - h.occurred_at) AS checkout_seconds,
       extract(epoch FROM o.starts_at - o.occurred_at) AS lead_seconds,
       outcomes.converted, outcomes.cancelled, outcomes.failed, outcomes.checked_in
FROM feature_event o
LEFT JOIN feature_event h ON h.tenant_id = o.tenant_id AND h.slot_id = o.slot_id
    AND h.kind = 'hold.created' AND h.subject_id = o.hold_id
CROSS JOIN LATERAL (
    SELECT count(*) FILTER (WHERE e.kind = 'hold.converted' AND e.hold_id = o.hold_id) > 0 AS converted,
           count(*) FILTER (WHERE e.kind = 'order.cancelled') > 0 AS cancelled,
           count(*) FILTER (WHERE e.kind = 'order.failed') > 0 AS failed,
           count(*) FILTER (WHERE e.kind = 'ticket.checked-in') AS checked_in
    FROM feature_event e
    WHERE e.tenant_id = o.tenant_id AND e.slot_id = o.slot_id AND e.order_id = o.order_id
) outcomes
WHERE o.kind = 'order.confirmed';
GRANT SELECT ON booking_features TO spotlock_ai_runtime;
