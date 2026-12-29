---
title: "Cost model"
---

How the gateway computes `cost_usd` and `cache_savings_usd` per
request, and how the per-(provider, model) price table itself is
configured. Also the basis of the cost simulation experiments in
`BENCHMARKS.md`.

## Price table: `cost-model.yaml`

External, flat YAML, one entry per (provider, model) pair, in input/output
price per 1,000,000 tokens:

```yaml
models:
  - provider: mock-primary
    model: mock
    inputPricePerMillion: 0.50
    outputPricePerMillion: 1.50
```

Two optional fields price a provider's prompt cache:
`cacheWritePricePerMillion` (Anthropic `cache_creation_input_tokens`)
and `cacheReadPricePerMillion` (Anthropic `cache_read_input_tokens`,
OpenAI `prompt_tokens_details.cached_tokens`, Gemini
`cachedContentTokenCount`; OpenAI and Gemini include those tokens in
their prompt count, and the gateway splits them out). Either one
left out falls back to `inputPricePerMillion`, so existing entries and
providers with no prompt cache price exactly as before:

```yaml
  - provider: anthropic-main
    model: claude-sonnet-4-5
    inputPricePerMillion: 3.00
    outputPricePerMillion: 15.00
    cacheWritePricePerMillion: 3.75
    cacheReadPricePerMillion: 0.30
```

Loaded at startup by `CostModelRepository` (`gateway-observability`)
and hot-reloadable, like `routing.yaml`: edit the file and call
`POST /admin/cost-model/reload` (admin key required). A missing or
invalid file is rejected with `400` and the previous prices stay in
force until a reload succeeds, so a typo can't zero out cost tracking.

Prices for `mock-primary`/`mock-fallback` are illustrative, chosen to be
easy to hand-verify ($0.50 input / $1.50 output per 1M tokens), since
there is no real invoice to match against for a mock provider. Real
provider prices (Gemini, OpenAI, etc.) live in this same file alongside
them - the shipped `cost-model.yaml` already carries a few, priced at
each vendor's published rates at the time of writing. Check current
pricing before relying on them.

Embedding models (`POST /v1/embeddings`) use the same entry shape with
`outputPricePerMillion: 0.0`, since an embedding has no completion
tokens; cost is `input_tokens * inputPricePerMillion / 1,000,000`. The
output price may also be left out.

A chat model's entry must have both an input and an output price; write `0`
for a price of nothing. An embedding needs only the input price. If a price
that a request needs is missing, or is negative, the file still loads, but
the entry does not price that request: its model is
[unpriced](#built-in-catalogue-and-unpriced-models), and no `"*"` or
built-in price takes its place. Each load logs one warning per incomplete
entry, naming the provider, the model and the price at fault. A price that
is not a number makes the whole file invalid.

### Which entry prices a request

The entry of the model that served it. A route may list one provider more
than once with different models, and after a failover or a retry the price
is that of the attempt that produced the answer, for chat, streams,
embeddings, cache judges, classifiers and shadow calls alike. If that model
has no entry, an entry whose `model` is the route alias is used. So a route
`claude-sonnet-4-5` that fails over from Anthropic's `claude-sonnet-4-5` to
Bedrock's `anthropic.claude-sonnet-4-5-20250929-v1:0` needs one entry, for
`claude-sonnet-4-5`. The alias entry is not used in one case: when the same
provider is on the route with both the model that served and another model
whose name is the alias. The entry is then that other model's price, and the
one that served is unpriced until it has an entry.

## Built-in catalogue and unpriced models

The same catalogue is packaged in the libraries, so an application on
the [Spring Boot starter](/docs/spring-boot-starter/#what-an-answer-cost)
has it without a file of its own. The build copies this file; there is
no second list.

An entry's `provider` is normally a provider name from `routing.yaml`
(`openai-main`). An entry with `provider: "*"` prices that model ID for
any provider name, so the shipped file can price vendor models whatever
an operator calls their providers. The lookup tries the exact
(provider, model) pair first, then `("*", model)`: write an entry for
your own provider name to override a catalogue price, for example a
negotiated rate.

`cost-model.yaml` ships a catalogue of standard list prices for OpenAI,
Google Gemini, Anthropic, xAI, DeepSeek and Groq models, read from each
vendor's pricing page on 2026-12-03; each vendor block names its page.
It models the standard tier only: long-context surcharges, batch and
off-peak discounts, regional premiums and Gemini's per-hour cache
storage are not modelled. Mistral is not in the catalogue yet because
its pricing page does not show API model IDs. Local models (Ollama) have
no list price; add your own entries at `0` if you want them counted as
priced.

When a provider serves a request and no usable entry matches, the request is
recorded at `$0` and flagged rather than silently treated as free:

- the response carries `X-Aether-Cost-Unpriced: true` (chat that is not
  streamed, and embeddings);
- `aether_gateway_unpriced_requests_total{provider,model}` increases;
- the gateway logs one warning per (provider, model) naming the model to
  add or complete.

Cache hits and failed requests are never flagged.

## `cost_usd`: the math

`CostCalculator.costUsd(pricing, inputTokens, outputTokens)`
(`gateway-core`, pure, no I/O) computes:

```
cost_usd = (inputTokens  / 1,000,000) * inputPricePerMillion
         + (outputTokens / 1,000,000) * outputPricePerMillion
```

For a provider response that reports prompt-cache usage,
`CostCalculator.costUsd(pricing, usage)` prices each kind of input
token at its own rate. `usage.promptTokens` counts every input token,
so the uncached part is what is left after the cache tokens:

```
cost_usd = ((promptTokens - cacheWriteTokens - cacheReadTokens) / 1,000,000) * inputPricePerMillion
         + (cacheWriteTokens / 1,000,000) * cacheWritePricePerMillion
         + (cacheReadTokens  / 1,000,000) * cacheReadPricePerMillion
         + (completionTokens / 1,000,000) * outputPricePerMillion
```

Extended thinking tokens are part of Anthropic's `output_tokens`, so
they are priced at the output rate and counted against the key's
monthly token budget like any other completion token.

Token counts come from whichever source is authoritative for that
response path:

- **Non-streaming, served by a real provider call**: the actual
  `prompt_tokens`/`completion_tokens` the provider reported
  (`ChatCompletionResponse.usage()`), the same usage figures already
  used for quota reconciliation.
- **Streaming, served by a real provider call**: the usage the provider
  reports at the end of the stream, which each adapter puts on the
  stream's last chunk (`ProviderResponse.StreamChunk.usage()`):
  Anthropic's `message_start` input and `message_delta` output counts,
  the OpenAI-compatible final `usage` chunk (requested with
  `stream_options: {"include_usage": true}`), Gemini's
  `usageMetadata`, and Ollama's `prompt_eval_count`/`eval_count`. The
  same figures go to the request log, the metrics, and the quota
  reconciliation, so a streamed request is billed exactly like a
  non-streaming one. When no usage arrives - the client cancelled the
  stream (F1.5), it failed mid-way, or the provider simply reports
  none - the request's pessimistic pre-request estimate is used
  instead, all of it counted as output tokens, as before.
  A streamed request is priced at the chain member that actually
  served it, including after a failover before the first chunk, the
  same as a non-streaming request.
- **A cache hit (exact or semantic)**: `cost_usd` is always exactly
  `0` - nothing was paid, because no provider call happened. This is
  what makes `cache_savings_usd` meaningful as a genuine cost
  optimisation number rather than a notional one.

## Batch usage

Usage through the batch API (`/v1/batches`) is priced at the model's
input and output prices less its `batchDiscount`, a fraction from `0`
to `1` set per model in `cost-model.yaml`. Unset, it is `0.5`, the half
price every provider with a batch API charges today:

```
batch_cost_usd = cost_usd(input_tokens, output_tokens) * (1 - batchDiscount)
```

A batch's tokens are summed from its results file and billed once, the
first time that file is downloaded.

## `cache_savings_usd`: what a hit *would have* cost (F6.4)

Same `CostCalculator.costUsd(...)` function, applied to the cached
response's own recorded `usage` (prompt/completion tokens from when it
was originally generated and stored by the cache write
path), for a cache hit specifically. It answers "what would this exact
response have cost if it had gone to the provider instead." A response
cached from a stream records the usage the provider reported for that
stream, or zero if it reported none.

**Attribution for a cache hit.** A cache hit, by definition, did not
call any provider, so there is no `servedByProvider` value the way a
real completion has one - the stored response DTO carries no provider
attribution (the cache never modelled that field, since it
itself doesn't care who originally generated a response, only that it
did). To still produce a meaningful dollar figure and a meaningful
`provider` tag on the `X-Aether-*` metrics/log for a hit, `cost_usd`/
`cache_savings_usd` use the price of the requested route's *primary*
chain member (the first entry in `routing.yaml`'s chain for that
route/model) as a defensible stand-in for "what this would have cost
had it gone to the provider" - not a guess at which specific provider
would have actually served it, but the natural default given no better
signal exists. This choice is implemented once, in
`ServingModel` (`gateway-proxy`), and used identically for
both the `X-Aether-Cost-USD` response header and the `request_log`/
metrics values, so the three surfaces never disagree with each other.

## Provider prompt-cache savings

Separate from the gateway's own cache, a provider's prompt cache saves
money on the tokens it serves:

```
provider_cache_savings_usd = (cacheReadTokens / 1,000,000)
                           * (inputPricePerMillion - cacheReadPricePerMillion)
```

It counts only reads. The extra a cache write costs over the input price is
already in `cost_usd`, and is not subtracted here. It is reported as
the `aether_gateway_provider_cache_savings_usd_total` counter (tagged
`provider`/`model`/`api_key`), next to
`aether_gateway_provider_cache_read_tokens_total` and
`aether_gateway_provider_cache_write_tokens_total`. It is not written to
`request_log`.

## Where these numbers surface

- **Response headers**: `X-Aether-Cost-USD` on every response
  except a streamed miss, whose cost is only known once the stream
  ends (`0` for a cache hit). `X-Aether-Provider`,
  `X-Aether-Attempts` and `X-Aether-Failover-Chain` carry the
  `servedByProvider`/`upstreamAttempts`/`failoverChain` attribution `ResilientRouter`
  threads back through `ProviderResponse.Completion`/`ProviderError`,
  so a client can see *which* provider won and how many attempts it
  took.
- **`request_log`** (F6.2): `cost_usd` and `saved_usd` columns, written
  asynchronously on every request regardless of outcome (quota-rejected,
  cache hit, provider success, provider failure, or a streamed request
  that completed/was cancelled/errored).
- **Micrometer metrics** (F6.1): `aether_gateway_cost_usd_total` and
  `aether_gateway_savings_usd_total` counters, tagged by
  `provider`/`model`/`api_key`, feeding the Grafana dashboard's
  "cumulative spend vs. spend avoided" and "top keys by cost" panels
  directly.

## Known limitations

- A streamed response that is cancelled, fails mid-way, or comes from
  a provider that reports no streaming usage is costed at the
  pre-request estimate rather than a measured count (see above).
- A cache hit's cost/savings estimate is attributed to the route's
  primary provider's price, not the provider that actually generated
  the originally-cached response (not tracked). If a route's providers
  have meaningfully different prices for the same model, this
  understates or overstates savings depending on which provider
  actually served the original request. Worth revisiting if
  per-provider price divergence within one route becomes large enough
  to matter.
