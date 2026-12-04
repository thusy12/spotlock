CREATE TABLE order_outbox (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id uuid NOT NULL UNIQUE,
    tenant_id uuid NOT NULL,
    topic text NOT NULL,
    message_key text NOT NULL,
    body jsonb NOT NULL,
    published_at timestamptz
);

CREATE INDEX order_outbox_pending_idx ON order_outbox (id) WHERE published_at IS NULL;

ALTER TABLE order_outbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE order_outbox FORCE ROW LEVEL SECURITY;
