---
title: "ADR-016: Policy rules as configuration"
slug: docs/adr/policy-rules-as-configuration
sidebar:
  order: 16
---

## Context

Organisation rules ("keys tagged `team:research` may only use these
routes", "no request may set temperature above 1.2") had no home. The
gateway already has per-key controls stored through the admin API: PII
redaction, payload limits, tool-result screening, the reasoning budget cap
and session caps. Each of those is a typed setting with its own
enforcement point in the chat pipeline. Adding cross-cutting rules as yet
more per-key settings would scatter them further and make them hard to
review (issue #32).

## Decision

1. **A file, not a table.** Rules live in `policies.yaml`
   (`POLICIES_CONFIG_PATH`), versioned with the rest of the deployment
   config and hot-reloaded with `POST /admin/policies/reload`, the same
   way `routing.yaml` and `cost-model.yaml` are. No database migration is
   needed, so Postgres and SQLite (lite mode) behave the same. A missing
   file means no rules.
2. **A pure engine in gateway-core.** `PolicySet.evaluate(PolicyRequest)`
   has no I/O. Rules are ordered and the first match decides; a request no
   rule matches is allowed. Conditions in a rule are ANDed; each condition
   is optional. Rules match on key tags (any of), the route alias the
   client asked for (in / not in), `temperature`, `max_tokens` and
   `top_p` (strictly above a limit), and the providers, upstream models
   and regions of the chosen route's chain. Actions are `allow`, `deny`
   (a reason is required) and `force`.
3. **Policies gate access; per-key controls shape the request.** Policy
   evaluation runs right after the API key is resolved, before payload
   limits, the attachment cap, the quota reservation, tool-result
   screening, PII redaction, the cache and routing. A denied request
   therefore reserves no quota and reaches no provider. Rules do not
   replace or override the existing per-key controls: a request a policy
   allows still passes through all of them. Rules see the alias the client
   requested, before a tiered route rewrites it, because that is what an
   operator writes rules about.
4. **Loud, specific denials.** A denial is `403 policy_denied`, with the
   rule ID and reason in the body and the `X-Aether-Policy-Rule` header,
   and a log line carrying the rule ID, key ID and route.
5. **Residency is checked against the whole chain, before dispatch.**
   Provider, model and region conditions see every member of the chain
   of the route the request will use (after a tiered or A/B route picks
   its target), fallbacks included, because any of them may serve the
   request. Regions are not a property of provider adapters: operators
   declare them in `providerRegions` in `policies.yaml`, the same way for
   every provider type, and a provider without a declared region counts
   as outside every region. A residency rule therefore refuses a route
   that could fail over out of the region rather than trimming the
   chain at dispatch time, which keeps the engine pure and the outcome
   predictable.
6. **Force rules shape, then evaluation continues.** A `force` rule sets
   `temperature`, `max_tokens` or `top_p` and does not end evaluation,
   so a later `deny` still applies; the earliest force rule wins per
   parameter and conditions always see the request as sent. Forced
   requests carry `X-Aether-Policy-Forced`.
7. **Dry run is a file-level mode.** `mode: dry-run` evaluates every rule
   but enforces none; the response carries `X-Aether-Policy-Dry-Run` with
   the rule that would have denied it, and the match is logged; force rules
   change nothing.
8. **Reloads are all-or-nothing.** Unknown fields, unknown actions,
   modes or forced parameters, duplicate rule IDs, deny rules without a
   reason and force rules without a `set` reject the whole file with
   400; the previous rules stay in force.
9. **Visible and counted.** `GET /admin/policies` shows the rules in
   force; every match is counted in
   `aether_gateway_policy_matches_total{rule,outcome}`. The same rules
   apply to `/v1/embeddings`, where a denial releases the quota
   reservation and is recorded in the request log.

## Consequences

- Operators can review every organisation rule in one diff.
- Keys now carry their tags into the request pipeline (`ApiKeyContext`),
  so other features can use them too.
- Region data lives in `policies.yaml`, so adding a provider to
  `routing.yaml` without declaring its region makes it fail every
  `regionNotIn` rule until it is declared: residency fails closed.
- Chat completion denials happen before the quota reservation and, like
  the IP allowlist, are not written to the request log; they are logged
  with the rule ID and counted by the metric.
