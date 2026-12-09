-- Issue #116: the addresses (single IPs or CIDR blocks) a key may be used
-- from. No rows means the key is not restricted by address.
CREATE TABLE api_key_ip_allowlist (
    api_key_id UUID NOT NULL REFERENCES api_key(id) ON DELETE CASCADE,
    position   INT NOT NULL,
    entry      TEXT NOT NULL,
    PRIMARY KEY (api_key_id, position)
);
