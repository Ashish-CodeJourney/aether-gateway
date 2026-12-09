-- Issue #116: per-key spend anomaly detection. A key with a row is
-- watched; anomaly_action is alert (notify only) or block (notify and
-- pause the key until an operator unpauses it). paused_at is null unless
-- the key is paused; resumed_at is when it was last unpaused, so spend
-- before then is not counted again.
CREATE TABLE api_key_spend_anomaly (
    api_key_id     UUID PRIMARY KEY REFERENCES api_key(id) ON DELETE CASCADE,
    anomaly_action TEXT NOT NULL CHECK (anomaly_action IN ('alert', 'block')),
    multiplier     NUMERIC(12, 4) NOT NULL,
    min_spend_usd  NUMERIC(14, 6) NOT NULL,
    paused_at      TIMESTAMPTZ,
    resumed_at     TIMESTAMPTZ,
    alert_count    INT NOT NULL DEFAULT 0,
    last_alert_at  TIMESTAMPTZ
);
