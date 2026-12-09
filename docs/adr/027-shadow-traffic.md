---
title: "ADR-027: Shadow traffic with its own budget and records"
slug: docs/adr/shadow-traffic
sidebar:
  order: 27
---

## Context

Issue #29 asks for shadow mode: mirror a share of a route's requests to
a candidate route, give the client only the primary response, and record
the candidate's latency, cost and output, optionally scored by a judge
model. Shadow traffic must count toward a separate budget, never toward
the client key's quota, PII redaction must apply, and it must be off by
default. ADR-017 already settled A/B assignment; this decision covers
the shadow call itself.

The gateway already makes one kind of internal model call, the tier
classifier (issue #28). That call is the caller's own work, so it is
reserved against the caller's key quota, charged to their customer
budget and written to the request log under their key. A shadow call is
the operator's experiment, not the caller's work, so it needs different
accounting.

## Decision

1. **A shadow is a per-route block.** `shadow: {route, percent,
   daily_budget_usd, judge}` on a chain route. `route` and `judge` are
   chain routes in the same file, so any provider can be the candidate
   or the judge, and they are called through the ordinary routing use
   case (failover, breakers, pricing).
2. **Off the client path.** The mirror starts after the primary response
   is built and runs on a virtual thread; nothing the candidate does can
   delay or change the client's response. Sampling hashes a fresh
   request id, so it is uniform and needs no shared state.
3. **The dispatched request is mirrored.** The request is taken after
   PII redaction, payload limits and optimisation, so redaction applies
   to shadow traffic by construction. The primary's answer is kept for
   comparison only when nothing was redacted, so no shadow record holds
   restored PII.
4. **Separate accounting.** Shadow and judge calls are priced like any
   other call and counted in the request metrics under the key tag
   `shadow`, like the classifier's calls are counted there. Unlike them,
   they are not reserved against the caller's key quota, not charged to
   the caller's customer budget or spend-anomaly baseline, and not
   written to the request log (which feeds usage, customer spend
   rebuilds and receipts). Their cost lives in a `shadow_record` row
   (Flyway V30, SQLite lite schema 25).
5. **The budget is computed from the records.** Before each shadow call
   the day's (UTC) shadow spend for the route is summed from
   `shadow_record` and compared with `daily_budget_usd`. No extra
   counter or coordination is needed, the budget holds across replicas
   and restarts, and a zero or missing budget mirrors nothing.
6. **Judge scoring is a second shadow call.** With `judge:`, a
   successful shadow call is followed by a judge call that scores the
   candidate against the primary from 1 to 10; its cost is added to the
   same record and budget.

## Consequences

- Clients never see shadow latency or failures, and shadow spend never
  appears as theirs.
- Budget enforcement is approximate under concurrency: calls already in
  flight when the budget is reached still complete, so the day's spend
  can exceed the budget by the cost of those calls.
- The budget check reads the shadow records once per mirrored request;
  an index on `(route_alias, created_at)` keeps it cheap.
- Streamed primary requests are mirrored but not judged, because the
  gateway does not keep a streamed answer.
- Records are kept for `aether.shadow.retention-days` (default 30, at
  least 2 so the current budget day is complete) and purged at startup
  and daily by a scheduled job, in full and lite mode alike, following
  the request log partition scheduler's pattern.
