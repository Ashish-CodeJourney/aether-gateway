---
title: Caching
description: "Controlling the response cache per request, template-aware keys, the verified semantic cache and provider prompt caching."
sidebar:
  order: 4
---

The gateway caches whole responses (exact match, and semantic match where a route turns it on) and passes provider prompt-cache markers through. Why the cache is built the way it is - what can and cannot share an entry - is in [Semantic cache correctness](../design/cache-correctness.md).

## Controlling the cache per request

- `X-Aether-No-Cache: true` - bypass the cache entirely for this one request: it is never answered from the cache, and its response is not written back either. The header's presence is what counts, whatever its value.
- `X-Aether-Cache-Threshold: 0.97` - require a *stricter* similarity for a semantic hit on this one request, without touching `routing.yaml`. The value must be between the route's configured threshold (its `cache.threshold`, else the global `AETHER_CACHE_DEFAULT_THRESHOLD`, default `0.94`) and `1.0`; anything looser, or not a number, is rejected with `400 invalid_request`. Clients can never loosen matching, because anonymous callers share one cache namespace.

Whether a route caches at all, and whether it matches semantically or only exactly, is per-route configuration: `cache.semantic: false` in `routing.yaml` makes a route exact-only (identical requests only, no embeddings). See [Routing policy](../design/routing-policy.md).

### Caching a stable template with variable slots

When many requests share one long template and differ only in a few values, the cache keys on the template and the values instead of the full rendered text:

- A request with `X-Aether-Prompt` is cached on the prompt's id, its exact version and its `variables`. The same version with the same values (whitespace-normalised) is an exact hit. Publishing a new version is always a miss, so answers cached under the old version are never served.
- A route with `cache.template: true` in `routing.yaml` treats its system prompt as the template: the key is a hash of the normalised system prompt plus the other turns, and any edit to the system prompt is a miss.
- Semantic matching for these requests embeds only the variable part (the values, or the non-system turns). The template and version, and which value went into which variable, must match exactly for a semantic hit.
- If PII screening finds anything in the request, it is cached on its full redacted text instead.

This works the same for every provider. See [Semantic cache correctness](../design/cache-correctness.md#template-aware-keys-issue-112).

## Verified semantic cache

A semantic match only says two questions are close. "What is the capital of Austria?" and "What is the capital of Australia?" can score above the threshold and still need different answers. A route can name a judge route that must confirm each semantic near-match before it is served:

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

- **Only semantic near-matches are judged.** Exact hits are served as before, and a miss goes to the provider as before. `verify` on a route with `semantic: false` fails routing.yaml validation.
- **The judge is asked one question:** the request's latest user message and the cached answer, with an instruction to reply `yes` if the answer correctly answers the new question and `no` otherwise (at most 3 output tokens, temperature 0). The cached answer is served only on a plain `yes`; the response says `X-Aether-Cache: SEMANTIC_VERIFIED_HIT`.
- **It fails closed.** A `no`, any other reply, a judge error or no answer within `timeoutMs` treats the near-match as a miss: the provider answers, the response says `X-Aether-Cache: SEMANTIC_REJECTED`, and the provider's answer is stored in the cache. An unverified entry is never served.
- **The judge's call is the caller's**, like the [tier classifier's](routing.md#cost-aware-tiered-routing): it goes through normal routing (any provider), is reserved against and reconciled to the caller's key quota and customer budget, and counts towards the key's spend-anomaly window. If the key's quota or budget refuses it, the call is not made and the near-match is not served.
- **Visibility.** The judge's call is a separate request-log entry on the judge route whose `linkedRequestId` (`GET /admin/requests`) is the id of the request it judged; that request's own entry has `cache_outcome` `SEMANTIC_VERIFIED_HIT` or `SEMANTIC_REJECTED`. The response carries `X-Aether-Cache-Verify-Ms` and `X-Aether-Cache-Verify-Cost-USD`, and every verdict increments `aether_gateway_cache_verifications_total{route, outcome}` (`confirmed`, `rejected`, `timeout`, `error`) and is timed in `aether_gateway_cache_verification_duration`.
- **Receipts** include the judge in `cost_usd`. A verified hit's `cost_saved_usd` is what the cache saved minus the judge's cost; a rejected near-match is a `miss` whose `cost_saved_usd` is reduced by the judge's cost (it can be negative), so receipt totals never overstate what verification saved.

On a timeout the judge's call is abandoned but may still finish at its provider; when it does, it is logged and charged like any other judge call. Every provider behaves the same: the judge route may use any provider the gateway supports.

## Provider prompt caching

Prompt-cache markers (`cache_control`) currently reach the `anthropic`, `bedrock` and `vertex` (Anthropic publisher) provider types only; `bedrock-converse` ignores them but reads Converse's `cacheReadInputTokens` / `cacheWriteInputTokens` into usage. A `vertex` provider with `publisher: google` behaves like `gemini` in every table above. OpenAI and Gemini cache long prompts on their own; the gateway reads how many prompt tokens they served from cache (OpenAI `prompt_tokens_details.cached_tokens`, Gemini `cachedContentTokenCount`) and prices and reports them the same way. A request that fails over to a provider without a feature is still answered, without that feature.


Mark what Anthropic should cache with `cache_control`, the same way you would in Anthropic's own API. The gateway accepts it in three places on an OpenAI-format request:

- **On a message's content parts.** `content` may be an array of `{"type": "text", "text": ...}` parts. The text is joined, and the `cache_control` of the last part that has one marks the message.
- **On a message** directly, as a `cache_control` field. Works on `system`, `user`, `assistant` and `tool` messages. A marked system prompt is sent as a cached text block; a marked turn has the marker on its last content block.
- **On a tool definition**, as a top-level `cache_control` next to `type` and `function`.

```json
{
  "model": "claude",
  "messages": [
    {"role": "system", "content": "<a long style guide>", "cache_control": {"type": "ephemeral"}},
    {"role": "user", "content": [{"type": "text", "text": "<a long document>", "cache_control": {"type": "ephemeral", "ttl": "1h"}}]}
  ]
}
```

Anthropic's cache counts come back in `usage`: `prompt_tokens` counts every input token (cached or not, as OpenAI's does), `prompt_tokens_details.cached_tokens` and `cache_read_input_tokens` are the tokens read from the cache, and `cache_creation_input_tokens` the tokens written to it. A non-streamed response also carries `X-Aether-Provider-Cache-Read-Tokens` and `X-Aether-Provider-Cache-Write-Tokens`. Cache writes and reads are priced separately (see [cost model](../design/cost-model.md)).

To cache long system prompts without changing clients, set `aether.providers.anthropic.auto-cache-system-min-chars` (env `AETHER_PROVIDERS_ANTHROPIC_AUTO_CACHE_SYSTEM_MIN_CHARS`) to a character count. A system prompt at least that long, with no marker of its own, gets an `ephemeral` breakpoint. It is `0` (off) by default.
