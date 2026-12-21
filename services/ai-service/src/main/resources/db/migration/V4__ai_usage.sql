CREATE VIEW ai_usage_event WITH (security_invoker = true) AS
SELECT tenant_id, id AS source_id, created_at AS occurred_at, 'prediction' AS kind FROM prediction_audit
UNION ALL
SELECT tenant_id, request_key, created_at, 'draft' FROM assistant_audit;
GRANT SELECT ON ai_usage_event TO spotlock_ai_runtime;
