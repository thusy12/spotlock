-- Each issued ticket is an immutable usage event, including after cancellation.
-- Historical rows have no reliable issuance timestamp.
ALTER TABLE ticket ADD COLUMN issued_at timestamptz;
ALTER TABLE ticket ALTER COLUMN issued_at SET DEFAULT clock_timestamp();
CREATE INDEX ticket_usage_month ON ticket (tenant_id, issued_at);
CREATE INDEX checkout_reporting_period ON checkout_order (tenant_id, starts_at);
CREATE VIEW order_usage_event WITH (security_invoker = true) AS
SELECT tenant_id, id AS source_id, issued_at AS occurred_at, 'ticket' AS kind
FROM ticket WHERE issued_at IS NOT NULL
UNION ALL
SELECT tenant_id, order_id, issued_at, 'booking'
FROM ticket WHERE position = 1 AND issued_at IS NOT NULL;
GRANT SELECT ON order_usage_event TO spotlock_order_runtime;
