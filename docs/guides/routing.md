---
title: Routing
description: "Cost-aware tiered routing, A/B traffic splits between routes and prompt versions, and shadow traffic."
sidebar:
  order: 3
---

Every request names a route alias, and the route lists the providers to try in order: a provider that fails before answering (or, for a stream, before its first chunk) is skipped for the next one. How the chain is walked, and what counts as a failure, is in [Routing policy](../design/routing-policy.md). This page covers the routing features layered on top.

## Cost-aware tiered routing

A tiered route sends easy prompts to a cheaper model and the rest to a more capable one. Each tier is an ordinary route in `routing.yaml`, with its own provider chain, weights and failover, so any provider can be on either side (a small Llama on Groq or Ollama against a frontier model on OpenAI, Anthropic, Gemini, Vertex or Bedrock):

```yaml
routes:
  - alias: smart-cheap
    chain:
      - { provider: groq-main, model: llama-3.1-8b-instant }
      - { provider: ollama-local, model: llama3.2 }
  - alias: smart-strong
    chain:
      - { provider: openai-main, model: gpt-4.1 }
      - { provider: gemini-main, model: gemini-2.5-pro }
  - alias: smart
    strategy: tiered
    mode: shadow            # or active (the default)
    tiers:
      cheap: smart-cheap
      strong: smart-strong
    classifier:             # optional; these are the defaults
      type: heuristic
      maxPromptChars: 2000
      maxMessages: 6
```

Clients call `"model": "smart"`. The heuristic classifier picks the strong tier when the request offers or uses tools, contains a code fence (```` ``` ````), has more than `maxPromptChars` characters of message content in total, or has more than `maxMessages` messages; anything else goes to the cheap tier. If the classifier fails, the strong tier is used.

**Model-based classifier.** Instead of the heuristic, a small model can judge each request. Point `classifier.route` at any chain route (a small Gemini, Llama or Haiku model, for example) and give it a latency budget:

```yaml
    classifier:
      type: model
      route: smart-cheap    # any chain route in this file
      timeoutMs: 300        # optional; default 500
```

The gateway sends the classifier route the latest user message (up to 4,000 characters) with an instruction to answer `cheap` or `strong`, through the normal routing path, so that route's chain and failover apply. If the answer does not arrive within `timeoutMs`, the call fails, or the answer names neither tier, the request goes to the strong tier. The classifier call adds up to `timeoutMs` to each request on the route, including in shadow mode, where recording its choice is the point. When `X-Aether-Tier` forces a tier, the model is not called and `X-Aether-Tier-Classified` reports the forced tier. The call is the caller's: it is reserved against and reconciled to the calling key's quota and the request's customer budget like any request (if either rejects it, the model is not called and the strong tier serves), and it is written to the request log as its own row under the caller's key and attribution, with the classifier route as `route_alias`, its own provider, model, tokens and cost, and counted in the cost metrics.

- **Shadow mode** (`mode: shadow`) is for rollout: every request is served by the strong tier, exactly as before, and the classifier's choice is only recorded. Watch `X-Aether-Tier-Classified`, the request log and the metric below, then switch to `mode: active`.
- **Forcing a tier:** `X-Aether-Tier: cheap` or `X-Aether-Tier: strong` overrides the classifier, in either mode. Any other value is `400 invalid_request`. The header is ignored on a route that is not tiered.
- **Failover** happens inside the chosen tier, following that tier's chain. A request is never moved to the other tier because its tier failed.
- **Visibility:** the response carries `X-Aether-Tier` and `X-Aether-Tier-Classified`. The request log records the tiered alias as `route_alias` with `tier` and `tier_classified` (`GET /admin/requests`), and every decision increments `aether_gateway_tier_decisions_total{route, classified, tier, source}`, where `source` is `classifier`, `shadow` or `override`. Cost per tier comes from the existing cost metrics, which are tagged with the serving provider and model.
- **Estimated savings:** for a request the cheap tier served, the gateway prices the same token usage at the strong tier's first chain member and reports the difference as the estimated savings (never negative; `0` when the strong tier served the request, when the strong tier's model has no price, or for a cache hit). It appears as `X-Aether-Tier-Savings-USD` on non-streamed responses, as `aether.tier_savings_usd` in a streamed response's final chunk, in the request log's `tier_savings_usd` column, in `aether_gateway_tier_savings_usd_total{route}`, and in `GET /admin/costs`, which totals cost and savings per tiered route. At startup `GET /admin/costs` reads its totals back from the request log, so they survive a restart; they cover the rows the request log still holds (in lite mode the in-memory and SQLite logs keep only the most recent `aether.lite.request-log.capacity` rows, and the in-memory log starts empty). To estimate the effect on your own traffic before switching a route to `active`, run shadow mode; for a corpus-based estimate, `TieredRoutingSimulationExperimentTest` in `gateway-bench` (`./gradlew :gateway-bench:integrationTest --tests '*TieredRoutingSimulation*'`) writes `experiment-9-tiered-routing.md` to `gateway-bench/build/bench-results/`.
- Caching follows the tier that serves the request (its `cache:` block). The tiered route itself has no chain and no cache of its own.
- A tier must name a chain route defined in the same file; a tiered route cannot be a tier of another one. Both are checked when `routing.yaml` is loaded or reloaded.

Tiering applies to `/v1/chat/completions`, `/v1/messages` and `/v1/responses`, streamed or not.

## A/B traffic split between routes

An A/B route splits real traffic between two or more ordinary routes so a candidate model (or provider, or chain) can be compared with the current one before switching. Each arm is a chain route in `routing.yaml`, so any provider can be on any arm:

```yaml
routes:
  - alias: chat-v1
    chain:
      - { provider: openai, model: gpt-4o-mini }
  - alias: chat-v2
    chain:
      - { provider: gemini, model: gemini-2.0-flash }
  - alias: chat
    strategy: ab
    sticky: key            # key (default) or session
    arms:
      - { name: control,   route: chat-v1, weight: 90 }
      - { name: candidate, route: chat-v2, weight: 10 }
```

Clients call `"model": "chat"`.

- **Split:** each caller lands on an arm with probability proportional to its `weight`. A weight of `0` takes an arm out of rotation without removing it.
- **Stickiness:** assignment is a hash of the A/B alias and a sticky value, not a random draw, so a caller keeps its arm on every request and across gateway restarts. With `sticky: key` the sticky value is the API key (the client IP for anonymous traffic). With `sticky: session` it is `X-Aether-Session-Id`, falling back to the key when the header is absent. Changing the weights moves only the callers whose bucket crosses an arm boundary.
- **Visibility:** the response carries `X-Aether-AB-Arm`. The request log records the A/B alias as `route_alias` with the arm in `ab_arm` (`GET /admin/requests`), and every assignment increments `aether_gateway_ab_assignments_total{route, arm}`. Cost, latency and errors per arm come from the request log, and from the existing request metrics, which are tagged with the serving provider and model.
- Quota, PII redaction, caching (the arm's `cache:` block), failover and pricing all follow the arm that serves the request, exactly as if the client had called that route. A request is never moved to another arm because its arm failed.
- An arm must name a chain route defined in the same file (not a tiered or A/B route); arm names must be unique and the weights must add up to more than zero. These are checked when `routing.yaml` is loaded or reloaded.

A/B routing applies to `/v1/chat/completions`, `/v1/messages` and `/v1/responses`, streamed or not.

### A/B between prompt versions

An arm can also name a version (or alias) of a [prompt registry](prompts.md#the-prompt-registry) prompt with `prompt:`. A request that sends `X-Aether-Prompt: <name>@<anything>` then renders that version of the named prompt instead of the one in its header, so two arms on the same route compare prompt versions on real traffic:

```yaml
  - alias: support
    strategy: ab
    sticky: session
    arms:
      - { name: control,   route: chat-v1, weight: 50, prompt: 3 }
      - { name: candidate, route: chat-v1, weight: 50, prompt: 4 }   # or an alias, e.g. prompt: candidate
```

The arm is chosen with the same sticky hash as the route, so a caller keeps both its route and its prompt version. `X-Aether-Prompt-Version` reports the version rendered and `X-Aether-AB-Arm` the arm. An arm without `prompt:` leaves the client's reference alone, and requests without `X-Aether-Prompt` are unaffected. Prompt arms apply to `/v1/chat/completions`, where `X-Aether-Prompt` is read.

### Shadow traffic

A chain route can mirror a share of its requests to a candidate route with a `shadow:` block. The client only ever gets the primary route's response; the candidate is called afterwards on a background thread, so it adds no latency to the client and its failures are never seen by the client:

```yaml
  - alias: chat
    chain:
      - { provider: openai, model: gpt-4o-mini }
    shadow:
      route: chat-v2           # a chain route in the same file; any provider
      percent: 10              # share of requests mirrored, 0-100
      daily_budget_usd: 5.00   # shadow spend per UTC day; 0 or absent mirrors nothing
      judge: judge-route       # optional: a chain route that scores the candidate's answer
```

- **Off by default.** A route without `shadow:` is never mirrored.
- **Sampling:** each request is mirrored with probability `percent`/100, so at 10% about one request in ten produces a shadow record.
- **What is mirrored:** the request as it was dispatched to the primary, so [PII redaction](security.md#pii-redaction), payload limits and the route's optimisations already apply; the shadow call is never streamed.
- **Separate budget:** shadow calls are not reserved against the caller's key quota, not charged to their [customer budget](cost.md#per-customer-monthly-budgets) or spend-anomaly baseline, and not written to the request log, so they never show up as the caller's spend. They are priced from `cost-model.yaml` like any other call, counted in the request metrics under the key tag `shadow`, and charged to the route's own `daily_budget_usd`: once that day's shadow spend (candidate plus judge, summed from the shadow records) reaches it, no further shadow calls are made until midnight UTC and `aether_gateway_shadow_requests_total{outcome="skipped_budget"}` counts the skipped ones.
- **Shadow records:** each mirrored request stores the candidate's status, latency, tokens, cost and answer next to the primary's latency and answer (`GET /admin/experiments/shadow/{route}/records`). The primary's answer is stored only when no PII was redacted from the request, so a record never holds restored PII. Lite mode keeps them in the SQLite data file (in memory without a data directory), full mode in Postgres. Records older than `aether.shadow.retention-days` (default 30, see [configuration](../configuration.md)) are deleted at startup and once a day, in every mode.
- **Judge scoring:** with `judge:`, a successful shadow call is followed by a call to the judge route, which sees the user's latest message, the primary answer and the candidate answer and replies with a score from 1 (candidate much worse) to 10 (much better), 5 meaning as good. The judge may be any provider. Its cost counts toward the shadow budget; an answer that is not a number from 1 to 10 leaves the record unscored. Streamed primary requests are mirrored but not judged, because the gateway does not keep a streamed answer.
- `route` and `judge` must name chain routes in the same file and `percent` must be between 0 and 100; both are checked when `routing.yaml` is loaded or reloaded.

Shadowing applies to `/v1/chat/completions`, `/v1/messages` and `/v1/responses`, streamed or not. On an A/B or tiered route, the `shadow:` block of the chain route that served the request applies.

### Comparing arms and shadows

`GET /admin/experiments` (and the console's **Experiments** screen) compares, per A/B arm, requests, error rate, average latency, total and average cost from the request log; and per shadowed route, mirrored calls, the candidate's error rate and average latency next to the primary's average latency, shadow spend and the judge's average score.
