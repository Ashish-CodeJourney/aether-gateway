---
title: "ADR-017: Deterministic, stateless A/B traffic assignment"
slug: docs/adr/ab-traffic-assignment
sidebar:
  order: 17
---

## Context

Operators want to compare a candidate model, provider or chain against
the current one on real traffic before switching (issue #29). A caller
should stay on one arm, otherwise its conversation flips between models
and per-arm numbers mix. The gateway runs as several stateless replicas
in full mode and as a single process in lite mode, so any assignment
scheme must give the same answer on every replica without a shared
store.

## Decision

1. **An A/B split is a route strategy.** `strategy: ab` in
   `routing.yaml`, next to `chain` and `tiered`. Each arm names an
   existing chain route and a weight. Arms reuse everything a chain
   route already has (failover, breakers, cache, pricing), and the A/B
   alias is resolved to the arm's alias before quota, cache and routing,
   the same seam tiered routing uses.
2. **Assignment is a hash, not a draw.** The bucket is the first 64 bits
   of SHA-256 over the A/B alias and the sticky value, modulo the total
   weight; the arm owning that bucket serves the request. Including the
   alias makes two A/B routes split the same callers independently.
3. **Stickiness is per API key by default, or per session.** The sticky
   value is the API key id (client IP for anonymous traffic), or the
   `X-Aether-Session-Id` header with `sticky: session`, falling back to
   the key.
4. **The arm is part of the request record.** `X-Aether-AB-Arm` on the
   response, `ab_arm` in the request log (Flyway V16, SQLite lite schema
   13), and `aether_gateway_ab_assignments_total{route, arm}`.

## Consequences

- No state, no coordination: every replica and every restart assigns a
  caller to the same arm. Assignments cannot be pinned by hand; an
  operator moves traffic only by changing weights, which moves just the
  callers whose bucket crosses an arm boundary.
- With few distinct callers the observed split can differ noticeably
  from the weights; it converges as callers grow.
- An arm may also name a prompt-registry version (`prompt:`); the same
  hash picks the prompt version, so a caller keeps route and prompt
  together. Shadow mirroring and judge scoring are decided separately
  in [ADR-027](027-shadow-traffic.md).
- Per-arm cost, latency and error rate are totalled from the request
  log's `ab_arm` column for `GET /admin/experiments` and the console.
