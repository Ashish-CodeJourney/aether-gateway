---
title: "ADR-018: Prompt evaluation runs and the promotion gate"
slug: docs/adr/prompt-evaluation-runs
sidebar:
  order: 16
---

## Context

The prompt registry (F7.1-F7.4) lets an operator add a version and point an
alias such as `production` at it, effective on the next request. Nothing
checks that the new version still does its job. Issue #30 asks for golden
test sets per prompt, a run that executes a version over its set "through the
gateway with normal routing, under a dedicated evaluation key", stored results
with cost and latency per case, and a per-prompt gate that blocks promotion
when the evaluation fails.

## Decision

1. **Cases loop back through the gateway's own HTTP endpoint.** The
   `EvaluationTargetPort` adapter (`LoopbackEvaluationTarget`, in
   `gateway-proxy`) posts each case to `http://127.0.0.1:<port>/v1/chat/completions`
   with `X-Aether-Prompt: name@version`, the case's `variables` and
   `X-Aether-No-Cache: true`. A case therefore takes exactly the path a client
   request takes: prompt rendering and variable validation, tiering, routing
   and failover, quotas, PII screening, cost accounting, telemetry and the
   request log. The alternative, calling the router in-process, would have
   meant duplicating the chat controller's long pipeline or skipping parts of
   it, and an evaluation that skips quota or PII checks would not show what
   production traffic sees. The cost is one local HTTP hop per case, which is
   small next to a model call. Cost comes from the `X-Aether-Cost-USD` header,
   tokens from the response's `usage`, latency is measured around the call.
2. **A dedicated evaluation key is configuration, not a new key type.**
   `aether.evaluation.api-key` (`AETHER_EVALUATION_API_KEY`) is sent as the
   bearer token, so evaluation spend shows up under that key in usage reports
   and budgets apply to it. It is an ordinary API key created via the admin
   API. Without it, cases are sent with no key.
3. **Scoring is deterministic in this increment.** `exact`, `contains` and
   `regex` expectations live in `gateway-core` as a sealed `Expectation`
   type. A run's score is the share of passing cases; it passes when the
   score reaches `min_score` (default 1.0). A gateway error fails the case and
   its reason is stored. JSON-schema and judge-model expectations are left
   for later; the judge must stay provider-neutral (any route alias can be
   the judge), which fits the same loopback path.
4. **Storage is a separate port.** `EvaluationStorePort` keeps one suite per
   prompt (cases plus `gate_required`) and every run, with per-case results as
   a JSON document. Implementations exist for Postgres (Flyway V18), the lite
   SQLite file (LiteSchema migration 15) and in-memory lite mode, all held to
   one contract test. Runs are keyed by prompt name and version number,
   matching how the registry addresses versions.
5. **The gate is checked where aliases are set.** With `gate_required` on,
   `PUT /admin/prompts/{name}/aliases/{alias}` refuses (409
   `evaluation_gate_failed`) unless the latest run for that version passed.
   It applies to every alias, rollbacks included: an operator rolling back
   to an old version with no passing run must evaluate it or turn the gate
   off first. That is deliberate; a rollback is also a promotion.
6. **Runs are synchronous.** The admin call returns when the last case
   finishes. Golden sets are expected to be small (tens of cases); an
   asynchronous run with progress polling can follow if sets grow.

## Consequences

- Evaluation traffic is real traffic: it consumes quota, costs money and
  appears in the request log and metrics under the evaluation key.
- The gateway needs to reach itself. The default base URL uses the bound
  port; `aether.evaluation.base-url` overrides it for unusual network setups.
- Not yet covered (issue #30 follow-ups): JSON-schema and judge-model
  scorers, `aether eval run` in the CLI, a console view of failures side by
  side, evaluating a route change (as opposed to a prompt version), and
  asynchronous or parallel runs.
