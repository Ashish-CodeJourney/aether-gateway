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
   is optional. This first version matches on key tags (any of), the
   route alias the client asked for (in / not in) and `temperature`
   (strictly above a limit). Actions are `allow` and `deny` (a reason is
   required).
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
5. **Dry run is a file-level mode.** `mode: dry-run` evaluates every rule
   but enforces none; the response carries `X-Aether-Policy-Dry-Run` with
   the rule that would have denied it, and the match is logged.
6. **Reloads are all-or-nothing.** Unknown fields, unknown actions or
   modes, duplicate rule IDs and deny rules without a reason reject the
   whole file with 400; the previous rules stay in force.

## Consequences

- Operators can review every organisation rule in one diff.
- Keys now carry their tags into the request pipeline (`ApiKeyContext`),
  so other features can use them too.
- Not yet covered, left to later increments of issue #32: matching on
  the resolved provider or region (needs evaluation after the routing
  decision), other request parameters, a "force parameter" action,
  applying rules to `/v1/embeddings`, recording denials in the request
  log and a metric of matches per rule.
