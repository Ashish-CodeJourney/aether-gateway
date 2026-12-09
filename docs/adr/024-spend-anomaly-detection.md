---
title: "ADR-024: Spend anomaly detection in process, pause state in the store"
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

1. **Detect on the request path, in memory.** Each priced request's cost is
   added to the key's spend history, kept in ten-second buckets for the
   detection window plus the baseline period. The check runs right after the
   cost is known, so the very next request can be refused. No query against
   the request log is needed per request.
2. **Baseline scaled to one window.** Anomalous means window spend at least
   the key's floor (`min_spend_usd`) and more than `multiplier` times the
   baseline period's spend scaled to the window's length. The floor stops a
   quiet key, whose baseline is zero, from alerting on its first requests.
3. **Settings and pause state are persisted; history is not.** A table
   (`api_key_spend_anomaly`: Flyway V24, LiteSchema 21) holds the action,
   multiplier, floor, `paused_at`, `resumed_at`, `alert_count` and
   `last_alert_at`. A pause therefore holds on every replica and survives a
   restart. The spend history is per instance and starts empty: with N
   replicas behind a balancer each sees roughly 1/N of a key's spend, which
   scales window and baseline alike, so the ratio test is unaffected; only
   the absolute floor is effectively per replica.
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

- No new infrastructure, and no extra read on the hot path beyond one row
  lookup per keyed request (as for IP allowlists).
- A gateway restart forgets the baseline; until it rebuilds, the floor is the
  effective threshold. Operators should set the floor to an amount they
  would want to hear about regardless of history.
- Provider-neutral: detection uses the gateway's own cost figures, so every
  provider is treated alike; unpriced models contribute nothing.

## Alternatives considered

- **Query the request log per request or on a schedule.** Accurate across
  replicas and restarts, but an aggregate query per request is too costly,
  and a schedule reintroduces the delay budget alerts already have.
- **Redis-backed shared history.** Would give a cluster-wide view in full
  mode, but lite mode has no Redis and the ratio test already tolerates
  per-replica history.
