ALTER TABLE api_key RENAME COLUMN max_thinking_budget_tokens TO max_reasoning_budget_tokens;
ALTER TABLE api_key ADD CONSTRAINT api_key_max_reasoning_budget_tokens_non_negative
    CHECK (max_reasoning_budget_tokens IS NULL OR max_reasoning_budget_tokens >= 0);
