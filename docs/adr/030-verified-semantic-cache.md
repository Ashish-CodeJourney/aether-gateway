---
title: "ADR-030: Verified semantic cache, a judge route that fails closed"
slug: docs/adr/verified-semantic-cache
sidebar:
  order: 30
---

## Context

Issue #111: the semantic cache serves any entry above the similarity
threshold. Close-but-different questions ("capital of Austria" and
"capital of Australia") can score above it, so operators keep thresholds
conservative and lose hit rate. The issue asks for an optional judge model
that confirms a near-match before it is served.

## Decision

1. **Per-route opt-in.** `cache.verify: {route, timeoutMs}` in
   routing.yaml names a chain route as the judge. Only semantic
   near-matches are judged; exact hits and misses are unchanged. `verify`
   with `semantic: false` is a validation error.
2. **Fail closed.** The judge is asked whether the cached answer answers
   the new question and must reply `yes` within the timeout. Anything else
   (a `no`, an unclear reply, an error, a timeout, or the caller's quota or
   budget refusing the call) is treated as a miss: the provider answers and
   its answer is stored. The headers are `SEMANTIC_VERIFIED_HIT` and
   `SEMANTIC_REJECTED`, so the outcome is never confused with an unverified
   `SEMANTIC_HIT`.
3. **The caller pays, as for the tier classifier.** The judge call goes
   through normal routing and pricing, is reserved against and reconciled
   to the caller's key quota and customer budget, and feeds the key's
   spend-anomaly window. The issue suggested charging a separate
   configurable key. We did not do that: every other gateway-initiated
   model call (the tier classifier of issue #28) is charged to the
   caller. A separate key would also let a client's traffic spend another
   key's quota, which quota and anomaly detection could not attribute.
4. **Linked log entry.** The judge's call is its own request-log row on
   the judge route with a new `linked_request_id` column (Flyway V33,
   LiteSchema 28) holding the judged request's id. That id is chosen before
   the cache lookup so the link exists even though the judge's row is
   written first. There is no foreign key, because the judged row is written
   later and the log is written asynchronously.
5. **Receipts count the judge.** A receipt's `cost_usd` includes the
   judge's cost. On a verified hit, `cost_saved_usd` is the cache saving
   minus the judge's cost. On a rejection it is the routing saving minus the
   judge's cost, which can be negative. Receipts never overstate what
   verification saved.

## Consequences

- Each near-match on a verified route adds one small model call and up to
  `timeoutMs` of latency. Exact hits stay free.
- A judge call that times out is abandoned but may still complete at its
  provider. It is then logged and charged, but the response that has
  already been sent reports a judge cost of `0`.
- The cache never serves an unverified near-match on a verified route,
  even while the judge provider is down. Hit rate falls to exact hits until
  the judge recovers.
