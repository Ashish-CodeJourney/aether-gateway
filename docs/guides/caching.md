---
title: Caching
description: "Controlling the response cache per request, template-aware keys, the verified semantic cache and provider prompt caching."
sidebar:
  order: 4
---

The gateway caches whole responses (exact match, plus semantic match where a route enables it) and passes provider prompt-cache markers through. What can and cannot share an entry is explained in [Semantic cache correctness](../design/cache-correctness.md). A penalty of `0`, a `logit_bias` of zeroes or `parallel_tool_calls: true` shares an entry with a request that leaves the parameter out.

Caching is configured per route in `routing.yaml` (`cache.semantic: false` makes a route exact-only, with no embeddings); see [Routing policy](../design/routing-policy.md).

Semantic matching needs the gateway's embedding model, which the full-mode image carries. Without it the gateway still runs and semantic routes fall back to exact matches; `GET /actuator/health/semantic-cache` reports which is the case ([the embedding model](production.md#the-embedding-model)). `AETHER_CACHE_SEMANTIC_ENABLED=false` turns semantic matching off for every route.

## Controlling the cache per request

[Stable](feature-status.md#stable) for exact-match caching · [Experimental](feature-status.md#experimental) for semantic matching, which misses its accuracy targets ([cache correctness](../design/cache-correctness.md)).

| Header | Effect |
|---|---|
| `X-Aether-No-Cache: true` | Not answered from the cache and not written to it. Presence counts, whatever the value |
| `X-Aether-Cache-Threshold: 0.97` | Stricter semantic similarity for this request. Must be between the route's threshold (`cache.threshold`, else `AETHER_CACHE_DEFAULT_THRESHOLD`, default `0.94`) and `1.0`; otherwise `400 invalid_request`. Clients can never loosen matching, because anonymous callers share one cache namespace |

When the cache was skipped, and why, shows in `X-Aether-Cache` (see [response headers](api.md#response-headers)).

### Caching a stable template with variable slots

[Beta](feature-status.md#beta) · New in 1.6.0.

When requests share a long template and differ only in a few values, the cache keys on the template plus the values:

- **`X-Aether-Prompt` requests** are keyed on prompt id, exact version and `variables` (whitespace-normalised). A new version is always a miss.
- **`cache.template: true` routes** treat the system prompt as the template: the key hashes the normalised system prompt plus the other turns; any system-prompt edit is a miss.
- **Semantic matching** embeds only the variable part. Template, version and which value went into which variable must match exactly.
- If PII screening finds anything, the request is cached on its full redacted text instead.

Same for every provider. Details: [template-aware keys](../design/cache-correctness.md#template-aware-keys-issue-112).

## Verified semantic cache

[Experimental](feature-status.md#experimental) · New in 1.6.0, unit-tested with a stub judge, and built on the semantic cache.

A semantic match only says two questions are close: "capital of Austria?" and "capital of Australia?" can score above the threshold. A route can name a judge route that must confirm each near-match before it is served:

```yaml
routes:
  - alias: judge
    chain:
      - provider: openai
        model: gpt-4o-mini
  - alias: support
    chain:
      - provider: anthropic
        model: claude-sonnet-4-5
    cache:
      enabled: true
      verify:
        route: judge       # a chain route in the same file
        timeoutMs: 2000    # optional, default 2000
```

- **Only semantic near-matches are judged.** Exact hits and misses are unchanged. `verify` with `semantic: false` fails validation.
- **The question:** the latest user message and the cached answer; reply `yes` or `no` (max 3 output tokens, temperature 0). Only a plain `yes` serves the cached answer: `X-Aether-Cache: SEMANTIC_VERIFIED_HIT`.
- **Fails closed.** `no`, any other reply, an error or a timeout is a miss: the provider answers, `X-Aether-Cache: SEMANTIC_REJECTED`, and the new answer is cached. An unverified entry is never served. A timed-out judge call may still finish and is then charged like any other.
- **The judge's call is the caller's**, like the [tier classifier's](routing.md#cost-aware-tiered-routing): normal routing (any provider), reserved against the key quota and customer budget, counted in the spend-anomaly window. If quota refuses it, the near-match is not served.
- **Visibility.** The judge call is its own request-log entry whose `linkedRequestId` (`GET /admin/requests`) is the judged request. Headers `X-Aether-Cache-Verify-Ms` and `X-Aether-Cache-Verify-Cost-USD`; metrics `aether_gateway_cache_verifications_total{route, outcome}` (`confirmed`, `rejected`, `timeout`, `error`) and `aether_gateway_cache_verification_duration`.
- **Receipts** include the judge in `cost_usd`. A verified hit's `cost_saved_usd` is the saving minus the judge's cost; a rejected near-match is a `miss` with `cost_saved_usd` reduced by the judge's cost (can be negative).

## Provider prompt caching

[Beta](feature-status.md#beta) · Tested against stub servers only.

| Provider type | Behaviour |
|---|---|
| `anthropic`, `bedrock`, `vertex` (Anthropic publisher) | `cache_control` markers forwarded; reads and writes reported |
| `bedrock-converse` | Markers ignored; `cacheReadInputTokens` / `cacheWriteInputTokens` reported |
| OpenAI, Gemini, `vertex` with `publisher: google` | Cache long prompts on their own; `cached_tokens` / `cachedContentTokenCount` reported and priced |

A request that fails over to a provider without markers is still answered, without them. On an OpenAI-format request, `cache_control` is accepted:

- on content parts (`{"type": "text", ...}`): text is joined and the last marked part marks the message;
- on a message (`system`, `user`, `assistant`, `tool`);
- on a tool definition, next to `type` and `function`.

```json
{
  "model": "claude",
  "messages": [
    {"role": "system", "content": "<a long style guide>", "cache_control": {"type": "ephemeral"}},
    {"role": "user", "content": [{"type": "text", "text": "<a long document>", "cache_control": {"type": "ephemeral", "ttl": "1h"}}]}
  ]
}
```

In `usage`, `prompt_tokens` counts every input token; `prompt_tokens_details.cached_tokens` and `cache_read_input_tokens` are cache reads, `cache_creation_input_tokens` cache writes. Non-streamed responses also carry `X-Aether-Provider-Cache-Read-Tokens` / `-Write-Tokens`. Reads and writes are priced separately ([cost model](../design/cost-model.md)).

To cache long system prompts without changing clients, set `AETHER_PROVIDERS_ANTHROPIC_AUTO_CACHE_SYSTEM_MIN_CHARS` (`aether.providers.anthropic.auto-cache-system-min-chars`, default `0` = off): an unmarked system prompt at least that long gets an `ephemeral` breakpoint.
