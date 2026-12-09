---
title: "ADR-024: Spend anomaly detection on the request path, history in Redis"
slug: docs/adr/spend-anomaly-detection
sidebar:
  order: 24
---

## Context

Issue #116 asks for per-key spend anomaly alerts: compare a key's recent
spend with a rolling baseline and, above a configurable multiple, alert
through the existing webhook channel and optionally pause the key
(`anomaly_action: alert|block`, `429 key_paused_anomaly`). Budget alerts
already exist, but they run on a five-minute schedule against month-to-date
usage, so they say nothing about the rate of spend and react too late for a
leaked key being drained.

## Decision

1. **Detect on the request path.** Each priced request's cost is added to
   the key's spend history (`SpendHistoryPort`), kept in ten-second buckets
   for the detection window plus the baseline period. The check runs right after the
   cost is known, so the very next request can be refused. No query against
   the request log is needed per request.
2. **Baseline scaled to one window.** Anomalous means window spend at least
   the key's floor (`min_spend_usd`) and more than `multiplier` times the
   baseline period's spend scaled to the window's length. The floor stops a
   quiet key, whose baseline is zero, from alerting on its first requests.
3. **Shared history in full mode, local in lite mode.** Every cost is
   written to a ten-second bucket (for the window) and to its five-minute
   bucket (for the baseline) in one write. In full mode these are two Redis
   hashes per key (`spend:<keyId>` and `spend:<keyId>:coarse`), updated by
   one Lua script and summed server-side, so a check is one round trip.
   Each hash expires after its retention with no spend and old buckets are
   pruned whenever a new one opens: with the defaults the fine hash holds
   about 32 fields and the coarse one about 290, so no check reads more
   than a few hundred. The baseline is read from whole five-minute buckets
   that end before the window starts, so it lags the window by up to five
   minutes. Every replica sees the whole of a key's spend, and the baseline
   survives gateway restarts. Lite mode has no Redis and keeps the same two
   bucket sizes in memory behind the same port; both pass one contract test
   (Testcontainers for Redis).
   Settings and pause state live in a table (`api_key_spend_anomaly`:
   Flyway V24, LiteSchema 21) with the action, multiplier, floor,
   `paused_at`, `resumed_at`, `alert_count` and `last_alert_at`, so a pause
   holds on every replica.
4. **One alert per window.** After an alert, the key does not alert again
   until a full window has passed. Unpausing records `resumed_at`; spend
   before it is not counted again, so an unpaused key is not re-paused by
   the spike it was paused for.
5. **Reuse the budget alert channel.** Alerts go to the configured budget
   alert webhooks (generic JSON and Slack) with the same retries, delivered
   off the request thread, and are counted in
   `aether_gateway_spend_anomalies_total`.
6. **Refuse before quota, after the IP allowlist.** A paused key is refused
   with 429 `key_paused_anomaly` right after the IP allowlist check, on every
   endpoint that takes an API key, and counted in
   `aether_gateway_key_refusals_total` alongside `ip_not_allowed`.

## Consequences

- No new infrastructure: full mode already depends on Redis for quotas.
  The hot path gains one settings row lookup per keyed request (as for IP
  allowlists) and, for priced requests, two Redis script calls.
- A check reads at most about 320 hash fields inside Redis with the
  defaults, instead of the 8,700 ten-second buckets a single-resolution
  history would need.
- In lite mode a restart forgets the baseline; until it rebuilds, the floor
  is the effective threshold.
- Provider-neutral: detection uses the gateway's own cost figures, so every
  provider is treated alike; unpriced models contribute nothing.

## Alternatives considered

- **Query the request log per request or on a schedule.** Accurate across
  replicas and restarts, but an aggregate query per request is too costly,
  and a schedule reintroduces the delay budget alerts already have.
- **In-memory history in every mode.** Simpler, but each replica saw only
  its share of a key's spend (so the floor was effectively per replica) and
  a restart forgot the baseline.
