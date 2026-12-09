-- Issue #26: batches finished across every provider. input_content holds
-- a batch input the gateway keeps itself for providers with no file API
-- (Anthropic, Gemini, Vertex and Bedrock get their requests at creation).
-- estimated_tokens is the input's token estimate, reserved against the
-- key's budget when a batch is created (reserved_tokens) and settled
-- once against real usage when the batch ends (settled). error_file_id
-- relays the provider's error file. input_tokens, output_tokens and
-- cost_usd record a settled batch's real usage for the admin API.
ALTER TABLE batch_file ADD COLUMN input_content BYTEA;
ALTER TABLE batch_file ADD COLUMN estimated_tokens BIGINT NOT NULL DEFAULT 0;
ALTER TABLE batch_job ADD COLUMN error_file_id TEXT;
ALTER TABLE batch_job ADD COLUMN reserved_tokens BIGINT NOT NULL DEFAULT 0;
ALTER TABLE batch_job ADD COLUMN settled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE batch_job ADD COLUMN input_tokens BIGINT;
ALTER TABLE batch_job ADD COLUMN output_tokens BIGINT;
ALTER TABLE batch_job ADD COLUMN cost_usd NUMERIC(14, 6);

CREATE INDEX ON batch_job (created_at) WHERE NOT settled;
