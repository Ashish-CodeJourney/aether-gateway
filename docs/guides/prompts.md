---
title: Prompts
description: "The versioned prompt registry and evaluating a prompt version before promoting it."
sidebar:
  order: 8
---

Keep prompts out of client code: version them in the gateway, reference them by alias, and test a version before promoting it.

## The prompt registry

[Stable](feature-status.md#stable)

Create and version a named prompt with the [admin API](admin-api.md), then reference it instead of inlining the text:

```bash
curl -X POST http://localhost:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "X-Aether-Prompt: support-reply@production" \
  -d '{"model": "mock", "messages": [], "variables": {"customer_name": "Alex"}}'
```

`support-reply@production` resolves the `production` alias to its current version. Repointing the alias takes effect on the next request, no restart. `X-Aether-Prompt-Version` on the response says which version served it.

### Evaluating a prompt version before promoting it

[Beta](feature-status.md#beta) · Completed in 1.6.0.

Store a golden test set per prompt, run it against any version, and optionally block promotion until it passes.

```bash
# 1. The test set: template variables and one expected property of the reply per case.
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

| Expectation `type` | Passes when |
|---|---|
| `exact` | The whole reply equals `value` |
| `contains` | The reply includes `value` |
| `regex` | `value` (Java regex) is found anywhere in the reply |
| `json_schema` | The reply is JSON (a Markdown code fence is allowed) satisfying the schema in `value` (a string). Checks `type`, `properties`, `required`, `additionalProperties: false`, `items`, `enum`; failures name the first violation, e.g. `$.status: not one of the allowed values` |
| `judge` | A judge route reads the rubric in `value` and the reply and answers PASS or FAIL; FAIL gives `judge: <reason>`. Set `AETHER_EVALUATION_JUDGE_MODEL` or pass `judge_model`; without one, a set with judge cases is rejected (400). Judge cost and latency are added to the case |

An invalid regex or schema, an empty rubric or an unknown type is rejected (400) when the set is saved.

- **How cases run.** Each case goes through the gateway's own `/v1/chat/completions` with `X-Aether-Prompt: <name>@<version>`: normal routing, failover, quotas, PII screening, cost accounting and request log, cache bypassed (judge calls too, at `temperature` 0). Cases run sequentially; the call returns when all finish. Set `AETHER_EVALUATION_API_KEY` to bill evaluation to a dedicated key (recommended; otherwise no key is sent). The gateway calls itself at `http://127.0.0.1:<server port>`, overridable with `AETHER_EVALUATION_BASE_URL`.
- **Result.** `201` with `id`, `score` (share of cases passed), `min_score` (default `1.0`), `passed` (`score >= min_score`) and per case `passed`, `output`, `failure` (including gateway errors), `latency_ms`, `cost_usd` (omitted for unpriced models), `input_tokens`, `output_tokens`. Errors: `404` unknown version, `409 evaluation_cases_missing`, `400` without `model`.
- **Reviewing.** The console's **Prompts** screen shows each version's runs and failing cases side by side; `aether eval show <run-id>` prints the same.
- **Promotion gate.** With `"gate_required": true`, `PUT /admin/prompts/{name}/aliases/{alias}` accepts only a version whose *latest* run passed, else `409 evaluation_gate_failed`. This applies to every alias and to rollbacks: re-run the old version's evaluation, or save the set with `"gate_required": false`, to roll back to a version with no passing run.
