ALTER TABLE checkout_order ADD CONSTRAINT checkout_tenant_order UNIQUE (tenant_id, id);

CREATE TABLE ticket (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    order_id uuid NOT NULL,
    slot_id uuid NOT NULL,
    position integer NOT NULL CHECK (position > 0),
    qr_payload text NOT NULL UNIQUE,
    status text NOT NULL DEFAULT 'VALID' CHECK (status IN ('VALID','USED','CANCELLED')),
    UNIQUE (tenant_id, order_id, position),
    FOREIGN KEY (tenant_id, order_id) REFERENCES checkout_order (tenant_id, id)
);

CREATE TABLE processed_hold_event (
    tenant_id uuid NOT NULL,
    event_id uuid NOT NULL,
    PRIMARY KEY (tenant_id, event_id)
);

CREATE TABLE refund_request (
    tenant_id uuid NOT NULL,
    order_id uuid PRIMARY KEY,
    intent_id text NOT NULL UNIQUE,
    amount bigint NOT NULL CHECK (amount > 0),
    currency varchar(3) NOT NULL,
    refund_id text UNIQUE,
    completed_at timestamptz,
    retry_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, order_id) REFERENCES checkout_order (tenant_id, id)
);
CREATE INDEX refund_due_idx ON refund_request (retry_at) WHERE completed_at IS NULL;

ALTER TABLE ticket ENABLE ROW LEVEL SECURITY;
ALTER TABLE ticket FORCE ROW LEVEL SECURITY;
ALTER TABLE processed_hold_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE processed_hold_event FORCE ROW LEVEL SECURITY;
ALTER TABLE refund_request ENABLE ROW LEVEL SECURITY;
ALTER TABLE refund_request FORCE ROW LEVEL SECURITY;

CREATE POLICY ticket_scope ON ticket TO spotlock_order_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);
CREATE POLICY hold_event_scope ON processed_hold_event TO spotlock_order_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);
CREATE POLICY refund_scope ON refund_request TO spotlock_order_runtime
    USING (tenant_id = NULLIF(current_setting('spotlock.tenant_id', true), '')::uuid);
GRANT SELECT, INSERT ON ticket, processed_hold_event, refund_request TO spotlock_order_runtime;
GRANT UPDATE (completed_at, refund_id, retry_at) ON refund_request TO spotlock_order_runtime;
GRANT SELECT (tenant_id, order_id, retry_at, completed_at) ON refund_request TO spotlock_order_publisher;
CREATE POLICY refund_discovery ON refund_request FOR SELECT TO spotlock_order_publisher
    USING (completed_at IS NULL AND retry_at <= statement_timestamp());
