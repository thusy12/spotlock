CREATE TABLE webhook_subscription (
    tenant_id uuid NOT NULL REFERENCES tenant(id),
    id uuid NOT NULL,
    request_key uuid NOT NULL,
    endpoint text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    active boolean NOT NULL DEFAULT true,
    PRIMARY KEY (tenant_id,id),
    UNIQUE (tenant_id,request_key)
);
CREATE UNIQUE INDEX one_live_endpoint ON webhook_subscription (tenant_id,endpoint) WHERE active;
CREATE TABLE webhook_delivery (
    tenant_id uuid NOT NULL,
    id uuid NOT NULL,
    subscription_id uuid NOT NULL,
    event_id uuid NOT NULL,
    body text NOT NULL,
    status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','SENT','FAILED')),
    attempts integer NOT NULL DEFAULT 0,
    next_attempt timestamptz NOT NULL DEFAULT clock_timestamp(),
    deadline timestamptz NOT NULL DEFAULT clock_timestamp() + interval '24 hours',
    replay_key uuid,
    PRIMARY KEY (tenant_id,id),
    FOREIGN KEY (tenant_id,subscription_id) REFERENCES webhook_subscription(tenant_id,id),
    UNIQUE (tenant_id,subscription_id,event_id),
    UNIQUE (tenant_id,replay_key)
);
CREATE INDEX webhook_due ON webhook_delivery (next_attempt) WHERE status='PENDING';
ALTER TABLE webhook_subscription ENABLE ROW LEVEL SECURITY;
ALTER TABLE webhook_subscription FORCE ROW LEVEL SECURITY;
ALTER TABLE webhook_delivery ENABLE ROW LEVEL SECURITY;
ALTER TABLE webhook_delivery FORCE ROW LEVEL SECURITY;
CREATE POLICY subscription_scope ON webhook_subscription TO spotlock_booking_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);
CREATE POLICY delivery_scope ON webhook_delivery TO spotlock_booking_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);
GRANT SELECT,INSERT,UPDATE(active) ON webhook_subscription TO spotlock_booking_runtime;
GRANT SELECT,INSERT,UPDATE(status,attempts,next_attempt,deadline,replay_key) ON webhook_delivery TO spotlock_booking_runtime;
GRANT SELECT(tenant_id,id,status,next_attempt) ON webhook_delivery TO spotlock_booking_scheduler;
CREATE POLICY webhook_due_discovery ON webhook_delivery FOR SELECT TO spotlock_booking_scheduler
    USING (status='PENDING' AND next_attempt <= statement_timestamp());
