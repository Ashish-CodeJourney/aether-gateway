-- Issue #28: what a tiered route's request saved against always using the
-- strong tier, so GET /admin/costs keeps its totals across a restart. NULL
-- for any request that was not served by a tiered route's provider call.
ALTER TABLE request_log ADD COLUMN tier_savings_usd NUMERIC(12,6);
