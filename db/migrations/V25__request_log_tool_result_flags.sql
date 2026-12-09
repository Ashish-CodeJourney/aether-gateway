-- Issue #31: the prompt-injection rules a request's tool results matched
-- (rule names only, never the content), shown in the session timeline.
ALTER TABLE request_log ADD COLUMN tool_result_flags TEXT[] NOT NULL DEFAULT '{}';
