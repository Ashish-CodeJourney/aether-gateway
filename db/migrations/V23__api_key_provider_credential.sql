-- Issue #115: "bring your own provider key". For a key, the stored
-- provider credential (provider_credential.name) each routing.yaml
-- provider uses instead of its own. No rows: the key uses every
-- provider's own credential. Names only - never secret material.
CREATE TABLE api_key_provider_credential (
    api_key_id      UUID NOT NULL REFERENCES api_key(id) ON DELETE CASCADE,
    provider        TEXT NOT NULL,
    credential_name TEXT NOT NULL,
    PRIMARY KEY (api_key_id, provider)
);
