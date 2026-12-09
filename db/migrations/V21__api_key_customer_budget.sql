-- Issue #109: per-end-customer monthly dollar budgets for a key. The row
-- with customer_id '*' is the default for customers without an override
-- ('*' can never be a valid X-Aether-Customer-Id). No rows means no budgets.
CREATE TABLE api_key_customer_budget (
    api_key_id  UUID NOT NULL REFERENCES api_key(id) ON DELETE CASCADE,
    customer_id TEXT NOT NULL,
    monthly_usd NUMERIC(14, 6) NOT NULL CHECK (monthly_usd >= 0),
    PRIMARY KEY (api_key_id, customer_id)
);

-- Issue #109: the end customer and feature a batch was created for, carried
-- onto the request log entry written when its results are billed.
ALTER TABLE batch_job ADD COLUMN customer_id TEXT;
ALTER TABLE batch_job ADD COLUMN feature_id TEXT;
