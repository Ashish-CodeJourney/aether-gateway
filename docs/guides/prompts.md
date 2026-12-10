---
title: Prompts
description: "The versioned prompt registry and evaluating a prompt version before promoting it."
sidebar:
  order: 8
---

## The prompt registry

Create and version a named prompt via the [admin API](admin-api.md), then reference it from a request instead of inlining the prompt text:

```bash
curl -X POST http://localhost:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "X-Aether-Prompt: support-reply@production" \
  -d '{"model": "mock", "messages": [], "variables": {"customer_name": "Alex"}}'
```

`support-reply@production` resolves the `production` alias of the `support-reply` prompt to whichever version it currently points at - repointing that alias via the admin API takes effect on the *very next* request, no gateway restart. The response carries `X-Aether-Prompt-Version` confirming which version actually served it.

### Evaluating a prompt version before promoting it

Store a golden test set per prompt, run it against any version, and optionally block promotion until the version passes.

```bash
# 1. The test set: each case gives the template variables and one expected property of the reply.
curl -X PUT http://localhost:8080/admin/prompts/support-reply/evaluation \
  -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY" -H "Content-Type: application/json" \
  -d '{"gate_required": true, "cases": [
        {"name": "greets by name", "variables": {"customer_name": "Alex"}, "expect": {"type": "contains", "value": "Alex"}},
        {"name": "has a ticket id", "variables": {"customer_name": "Sam"}, "expect": {"type": "regex", "value": "#\\d{4,}"}}
      ]}'

# 2. Run it against version 3 through a route of your choice.
curl -X POST http://localhost:8080/admin/prompts/support-reply/versions/3/evaluate \
  -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY" -H "Content-Type: application/json" \
  -d '{"model": "fast", "min_score": 1.0, "judge_model": "grader"}'

# or from the CLI; exits 1 when the run fails, so it can gate a deploy script
aether eval run support-reply 3 --model fast --judge-model grader
```

- **Expectation types:**
  - `exact` (the whole reply equals `value`), `contains` (the reply includes `value`) and `regex` (`value` is found anywhere in the reply, Java regex syntax).
  - `json_schema`: `value` is a JSON Schema (as a string); the reply must be JSON, optionally inside a Markdown code fence, that satisfies it. The keywords checked are `type` (one or a list), `properties`, `required`, `additionalProperties: false`, `items` and `enum`; other keywords are ignored. A failure names the first violation with its path, for example `$.status: not one of the allowed values`.
  - `judge`: `value` is a rubric in plain language ("Apologises and offers a refund"). A judge model reads the rubric and the reply and answers PASS or FAIL with a one-sentence reason; a FAIL fails the case with `judge: <reason>`. The judge is any route alias, so any provider can grade: set `AETHER_EVALUATION_JUDGE_MODEL` for a default, or pass `judge_model` on a run. The judge call goes through the gateway like the case itself (same evaluation key, cache bypassed, `temperature` 0), and its cost and latency are added to the case's. A run over a set with judge cases and no judge model is rejected with 400.

  An invalid regex, an invalid schema, an empty rubric or an unknown type is rejected with 400 when the set is saved.
- **How cases run:** each case is sent to the gateway's own `/v1/chat/completions` with `X-Aether-Prompt: <name>@<version>` and the case's `variables`, so it goes through normal routing, failover, quotas, PII screening, cost accounting and the request log, with the cache bypassed. Set `AETHER_EVALUATION_API_KEY` to bill evaluation traffic to a dedicated API key (recommended); without it, cases are sent with no API key. Cases run one after another and the call returns when the last one finishes. The gateway reaches itself at `http://127.0.0.1:<server port>`; override that with `AETHER_EVALUATION_BASE_URL` if needed.
- **Result:** `201` with the stored run: `id`, `score` (the share of cases that passed), `min_score` (default `1.0`), `passed` (`score >= min_score`) and, per case, `passed`, `output`, `failure` (why it failed, including gateway errors such as `gateway returned 400: prompt_variable_validation_failed: ...`), `latency_ms`, `cost_usd` (left out when the model is not priced in `cost-model.yaml`), `input_tokens` and `output_tokens`. `404` for an unknown prompt version, `409 evaluation_cases_missing` when the prompt has no cases, `400` without a `model`.
- **Reviewing results:** the operator console's **Prompts** screen lists each version's runs and shows a run's failing cases side by side (case, expectation, actual output, reason, cost, latency); `aether eval show <run-id>` prints the same in a terminal.
- **Promotion gate:** with `"gate_required": true`, `PUT /admin/prompts/{name}/aliases/{alias}` only accepts a version whose *latest* run passed; otherwise it answers `409 evaluation_gate_failed` and the alias stays where it was. This applies to every alias and to rollbacks too: re-run the evaluation for the old version, or save the set with `"gate_required": false`, to roll back to a version that has no passing run.
