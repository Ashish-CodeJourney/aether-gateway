-- Issue #109: the end customer (X-Aether-Customer-Id) and product feature
-- (X-Aether-Feature-Id) a request was attributed to. NULL when the caller
-- sent no attribution header.
ALTER TABLE request_log ADD COLUMN customer_id TEXT;
ALTER TABLE request_log ADD COLUMN feature_id TEXT;
CREATE INDEX ON request_log (api_key_id, customer_id, created_at);
