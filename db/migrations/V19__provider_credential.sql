-- Issue #115: provider credentials managed through the admin API. Only
-- AES-256-GCM ciphertext is stored: key_id names the master key it was
-- sealed under, nonce is the per-write random 96-bit IV (Base64) and
-- ciphertext carries the GCM tag (Base64). No plaintext column exists.
CREATE TABLE provider_credential (
    name        TEXT PRIMARY KEY,
    key_id      TEXT NOT NULL,
    nonce       TEXT NOT NULL,
    ciphertext  TEXT NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL
);
