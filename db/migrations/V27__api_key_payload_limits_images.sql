-- Issue #35: per-key cap on the decoded bytes of inline images in one
-- request. NULL means the key has no image limit.
ALTER TABLE api_key_payload_limits ADD COLUMN max_image_bytes BIGINT;
