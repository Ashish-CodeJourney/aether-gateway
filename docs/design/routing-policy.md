---
title: "Routing policy (routing.yaml)"
---

Reference for the YAML schema `RoutingYamlParser` (gateway-router) reads
(requirements F2). Loaded once at startup and on every
`POST /admin/routes/reload` (F2.7), from the filesystem path configured
via `aether.routing.config-path` (env var `ROUTING_CONFIG_PATH`, default
`routing.yaml` relative to the working directory) — a real file on disk,
not a classpath resource, since a classpath resource baked into the jar
cannot be hot-reloaded.

## Shape

```yaml
providers:
  <provider-name>:
    type: <provider type; "mock" when omitted>
    baseUrl: <http base URL the ProviderAdapter for this name calls; required, optional or unused depending on the type>
    timeouts:             # optional; limits for calls to this provider
      connect: 2s
      response: 5m        # also firstChunk, streamIdle

routes:
  - alias: <model name clients request, e.g. "mock" or "fast-chat">
    chain:
      - provider: <provider-name, must exist under providers:>
        model: <the model name to send to that provider>
        weight: <integer, optional>
      - provider: <provider-name>
        model: <model name>
        # weight omitted here: this entry is a strict, order-only fallback
    timeouts:             # optional; limits for requests through this route
      request: 30s        # the whole request, across every attempt
      response: 10s       # one non-streamed attempt
      firstChunk: 5s      # a stream's first chunk
      streamIdle: 15s     # silence between two chunks
    cache:                # optional; absent means caching is off for this route
      enabled: true
      semantic: false     # optional, default true; false = exact-match only
      template: true      # optional, default false; key on system prompt + other turns
      threshold: 0.94     # optional; defaults to aether.cache.default-threshold
      ttl: 6h             # optional, default 6h; s/m/h/d suffixes or ISO-8601
      verify:             # optional; a judge route confirms each semantic near-match
        route: judge      # a chain route in this file
        timeoutMs: 2000   # optional, default 2000
```

## Semantics

- **`providers`**: every name referenced by any route's `chain` must have
  an entry here. `type` selects which adapter in `gateway-providers`
  constructs it, and defaults to the mock adapter when omitted:

  | `type` | Adapter | Notes |
  |---|---|---|
  | `ollama` | `OllamaAdapter` | Local serving; no auth by default |
  | `gemini` | `GeminiAdapter` | camelCase wire format, key as a `?key=` query param |
  | `anthropic` | `AnthropicAdapter` | Messages API. **Never run against the live API** - see the adapter's javadoc |
  | `bedrock` | `BedrockAdapter` | Claude on AWS Bedrock (`InvokeModel` / `InvokeModelWithResponseStream`), SigV4-signed. Needs `region`; see below |
  | `bedrock-converse` | `BedrockConverseAdapter` | Any Bedrock-hosted model (Llama, Mistral, Amazon Nova, Cohere, Claude, ...) through the model-neutral Converse API (`Converse` / `ConverseStream`), SigV4-signed. Needs `region`; see below |
  | `vertex` | `VertexAdapter` | Google Vertex AI with service-account OAuth: Claude (`publisher: anthropic`, the default; `rawPredict` / `streamRawPredict`) or Gemini (`publisher: google`; `generateContent` / `streamGenerateContent?alt=sse`). Needs `region` and `project`; see below |
  | `openai`, `groq`, `openai-compatible` | `OpenAiCompatibleAdapter` | Anything speaking the OpenAI wire format, including LiteLLM, vLLM and TGI |
  | `echo` | in-process echo | Answers `Echo: ` and the last user message. No `baseUrl`, no key |
  | `mock` or omitted | `MockProviderAdapter` | Client for the `mock-provider` test server at `baseUrl` |

  The OpenAI-compatible presets and `azure-openai` are listed in [Providers](../guides/providers.md). Any other `type` is a configuration error: the file is rejected at startup and on reload.

  Each type declares whether it needs a `baseUrl`, has a default one, or derives it, and which other settings it cannot load without: see [Required settings per provider type](../guides/providers.md#required-settings-per-provider-type). A provider missing one is rejected at startup and on reload with a message naming the provider, its type and the setting, as is a route with no `alias`, a chain member with no `provider` or `model`, or one naming a provider that is not declared under `providers`.

  `apiKeyEnvVar` names the environment variable holding the credential,
  never the credential itself (F9.2), so this file stays safe to commit
  with real providers configured.
- **`routes[].alias`**: the value clients pass as `model` in
  `POST /v1/chat/completions`. At this phase, alias resolution is exact
  match only; predicate-based routing (F2.4: API-key tag, request size,
  `X-Aether-Route` header) is loaded but only `X-Aether-Route` forcing a
  specific alias is wired end-to-end so far.
- **`routes[].chain`**: an ordered list of candidate provider/model pairs.
  Entries **with** a `weight` are weighted-randomly ordered relative to
  each other on every request (F2.5); entries **without** a `weight` are
  strict, order-preserved fallbacks, always tried after every weighted
  entry, regardless of their position in the YAML list.
- **`timeouts`** on a provider or a chain route bound calls in time; a
  limit left out is inherited (route, then provider, then the global
  `aether.routing.timeouts.*`). The limits, their defaults and what
  happens when one is reached are in the
  [routing guide](../guides/routing.md#timeouts) (ADR-038).
- A chain member's circuit breaker is keyed by `provider:model` (F3.1),
  not by provider alone, so a bad model on an otherwise-healthy provider
  does not trip the breaker for that provider's other models. Its
  thresholds, the retries and the bulkhead size are properties for the
  whole gateway
  ([Retries, circuit breakers and bulkheads](../guides/routing.md#retries-circuit-breakers-and-bulkheads)).
- **`routes[].cache`** (F4.7): per-route response caching. Without a
  `cache:` block, or with `enabled: false`, every request for the alias
  goes to a provider.
  - **`semantic`** chooses how a request matches a stored response.
    `false` is **exact-only**: a response is reused only for an identical
    request (same messages and parameters), so it can never return one
    prompt's answer for a different prompt. An exact miss goes straight
    to the provider - no embedding is computed and no similarity search
    runs, and the stored entry carries no embedding at all, which also
    keeps it out of every other route's semantic search. `true` (the
    default when the key is absent, for backward compatibility) adds
    semantic matching on an exact miss: the prompt is embedded and the
    nearest stored prompts are accepted above `threshold`, subject to the
    entity/numeric guard (see [Semantic cache
    correctness](./cache-correctness.md)). Prefer `semantic: false` unless
    a route's answers can tolerate the semantic cache's measured
    false-hit rate.
  - **`template`** (issue #112) treats the route's system prompt as a
    template. The cache keys on a hash of the normalised system prompt
    plus the other turns, and semantic matching embeds only the other
    turns, so a long shared system prompt no longer dominates the
    similarity. Any edit to the system prompt is a miss. Requests that use
    a registered prompt (`X-Aether-Prompt`) are always keyed this way, on
    the prompt's id, version and variables, whatever this setting says.
    See [Semantic cache correctness](./cache-correctness.md#template-aware-keys-issue-112).
  - **`threshold`** is the cosine-similarity floor for a semantic hit.
    The threshold actually applied is, in order of precedence: a valid
    `X-Aether-Cache-Threshold` request header, then this route's
    `threshold`, then the global `aether.cache.default-threshold` (env
    var `AETHER_CACHE_DEFAULT_THRESHOLD`, default `0.94`).
  - **`X-Aether-Cache-Threshold`** can only make matching *stricter*: it
    must be a number between the route's effective threshold (above) and
    `1.0` inclusive, or the request is rejected with `400
    invalid_request` before any quota is reserved. Anonymous callers
    share one cache namespace, so a caller allowed to loosen the
    threshold could be served - and on a miss, seed - loose matches that
    other callers then receive. The header is validated on every route,
    including exact-only and uncached ones, where a valid value is simply
    unused.
  - **`ttl`** bounds how long an entry is served.

## Example: the local dev default (`routing.yaml` at repo root)

```yaml
providers:
  mock-primary:
    baseUrl: http://localhost:8082
  mock-fallback:
    baseUrl: http://localhost:8083

routes:
  - alias: mock
    chain:
      - provider: mock-primary
        model: mock
        weight: 100
      - provider: mock-fallback
        model: mock
```

A request for `"model": "mock"` always tries `mock-primary` first
(the only weighted entry, so weighted-random selection is trivial with
one candidate); if `mock-primary`'s breaker is open or its calls exhaust
their retry budget, the request fails over to `mock-fallback` next, per
F3.2.

Streaming requests (`"stream": true`) walk the chain the same way, with
the same breakers, bulkheads, retries and timeout budget, but only up to
the stream's first chunk. A retryable failure before then (408, 429,
any 5xx, a timeout, an unreachable provider, a lost connection or an
unusable response) moves on to the next member, after one more try on
the same member unless the failure was a timeout; a terminal one (any
other 4xx) is returned immediately. Once a chunk has been sent to the
client the stream is committed to that provider: a later failure ends
the stream with an `error` event rather than switching providers, which
would duplicate or corrupt output the client already has, and it is
recorded as a failure on that member's circuit breaker. A provider's
bulkhead slot is held for as long as its stream runs.

Which failures are retryable is one rule for every provider type and for
chat completions, streams and embeddings alike; the table is in the
[routing guide](../guides/routing.md#which-failures-fail-over).

## Example: one model across clouds

The same Claude model is served by Anthropic directly, by AWS Bedrock
and by Google Vertex AI. All three speak Anthropic's Messages API body
and stream events, so the `bedrock` and `vertex` adapters reuse the
Anthropic adapter's translation and differ only in endpoint and auth
(ADR-011). One alias can fail over across clouds:

```yaml
providers:
  anthropic-main:
    baseUrl: https://api.anthropic.com/v1
    type: anthropic
    apiKeyEnvVar: ANTHROPIC_API_KEY
  bedrock-us-east:
    type: bedrock
    region: us-east-1
    # baseUrl: https://bedrock-runtime.us-east-1.amazonaws.com   (default from region)
    awsAccessKeyIdEnvVar: AWS_ACCESS_KEY_ID           # default
    awsSecretAccessKeyEnvVar: AWS_SECRET_ACCESS_KEY   # default
    awsSessionTokenEnvVar: AWS_SESSION_TOKEN          # default; optional at runtime
  vertex-us-east5:
    type: vertex
    region: us-east5
    project: your-gcp-project
    serviceAccountEnvVar: VERTEX_SERVICE_ACCOUNT_JSON
    # baseUrl: https://us-east5-aiplatform.googleapis.com   (default from region)
    # publisher: anthropic                                    (default)
  vertex-gemini:
    type: vertex
    publisher: google
    region: us-central1
    project: your-gcp-project
    serviceAccountEnvVar: VERTEX_SERVICE_ACCOUNT_JSON

routes:
  - alias: claude
    chain:
      - provider: anthropic-main
        model: claude-sonnet-4-5
      - provider: bedrock-us-east
        model: anthropic.claude-sonnet-4-5-20250929-v1:0
      - provider: vertex-us-east5
        model: claude-sonnet-4-5@20250929
  - alias: gemini
    chain:
      - provider: vertex-gemini
        model: gemini-2.5-flash
```

- Each chain member names the model the way its host does: Bedrock model
  IDs (or inference-profile IDs such as `us.anthropic...`) and Vertex's
  `name@version` form are sent as-is.
- **`bedrock`**: `region` is required and is also the SigV4 signing
  region. Credentials are read from the three named env vars; the session
  token is only sent when its variable is set. Without an access key and
  secret the provider is reported at load and answers every call with
  `401 provider_credentials_missing` instead of reaching AWS; the router
  passes it over to the next chain member (issue #198). Bedrock's typed
  errors map onto the rule every provider follows: `ThrottlingException`
  (429), 5xx and mid-stream `throttlingException` (429) /
  `serviceUnavailableException` (503) / `modelTimeoutException` (408) are
  retryable; `ValidationException` and `AccessDeniedException` are terminal.
- **`vertex`**: `region` and `project` are required (`region: global`
  uses `https://aiplatform.googleapis.com`). `serviceAccountEnvVar` names
  a variable holding either the service-account JSON itself or a path to
  the JSON file. Access tokens are minted from the key (JWT bearer grant
  against the key's `token_uri`) and cached until 60 seconds before
  expiry. The key's `token_uri` must use `https` and its host must be
  `oauth2.googleapis.com` or one listed in `AETHER_VERTEX_TOKEN_HOSTS`
  (comma-separated); it also goes through the F9.3 private-address
  check. A key that fails either check stops the provider from loading.
  `publisher` selects the model family: `anthropic` (default, so existing
  configs are unchanged) calls `publishers/anthropic/models/{m}:rawPredict`;
  `google` calls `publishers/google/models/{m}:generateContent` and
  `:streamGenerateContent?alt=sse` with the same bearer token and the same
  request/response translation as the `gemini` adapter (tools, thinking,
  generation options, structured output, cached and thought token usage).
  Any other value stops the provider from loading. Embeddings through
  Vertex are not supported yet.
- **`credentials`** (`bedrock`, `bedrock-converse`, `vertex`): `static`
  (the default) keeps the env-var behaviour above; `default` uses the
  cloud's own default chain instead (AWS default credential chain or
  Google Application Default Credentials, see ADR-011 addendum). Any other
  value stops the provider from loading. With `default`, the
  `aws*EnvVar` and `serviceAccountEnvVar` settings are ignored.
- Both default `baseUrl` from `region` when omitted, and the resulting
  URL goes through the same F9.3 SSRF check as any other provider. That
  check rejects the cloud metadata addresses (`169.254.169.254`,
  `169.254.170.2`, `169.254.170.23`, `fd00:ec2::254`, `fd00:ec2::23`); only
  credential fetching may call them.
- Like the `anthropic` adapter, neither has been run against the live
  cloud APIs; they are tested against stub HTTP servers only.

## Example: non-Anthropic models on Bedrock

The `bedrock` type speaks Anthropic's Messages body through
`InvokeModel`, so it serves Claude only. The `bedrock-converse` type
speaks Bedrock's Converse API (`POST /model/{id}/converse` and
`/converse-stream`), one request format for every model Bedrock hosts.
It is a separate type rather than a `format:` option on `bedrock`
because the two share only transport (SigV4 signing and event-stream
framing, ADR-011): request translation, response parsing, stream events
and the set of supported features all differ, and a distinct type keeps
each adapter's behaviour and errors unambiguous in routing.yaml. Its
settings (`region`, the three credential env vars, optional `baseUrl`)
are the same as `bedrock`'s.

```yaml
providers:
  bedrock-converse-us-west:
    type: bedrock-converse
    region: us-west-2
  ollama-local:
    baseUrl: http://localhost:11434
    type: ollama

routes:
  - alias: llama-70b
    chain:
      - provider: bedrock-converse-us-west
        model: us.meta.llama3-3-70b-instruct-v1:0
      - provider: ollama-local
        model: llama3.3:70b
  - alias: nova-pro
    chain:
      - provider: bedrock-converse-us-west
        model: us.amazon.nova-pro-v1:0
```

- System messages become Converse `system` blocks; `max_tokens`,
  `temperature`, `top_p` and `stop` become `inferenceConfig`
  (`maxTokens`, `temperature`, `topP`, `stopSequences`), each sent only
  when the client sets it.
- Tools become `toolConfig`; assistant `tool_calls` and `role: "tool"`
  results become `toolUse` and `toolResult` blocks, with consecutive
  results merged into one user turn. Streamed tool calls arrive as
  `delta.tool_calls` fragments.
- `stopReason` maps to `finish_reason`: `max_tokens` → `length`,
  `tool_use` → `tool_calls`, `guardrail_intervened` / `content_filtered`
  end the request as `400 content_filtered`, anything else → `stop`. Usage, including
  `cacheReadInputTokens` and `cacheWriteInputTokens`, is read from the
  response or the stream's `metadata` event.
- Features Converse cannot express for every model are refused with a
  terminal `400` before AWS is called, not silently dropped: a JSON
  `response_format` (`response_format_not_supported`), `thinking` /
  `reasoning_effort` (`unsupported_parameter`), and
  `tool_choice: "none"` (`tool_choice_not_supported`). Prompt-cache
  markers are ignored. Sampling parameters `inferenceConfig` has no
  field for, such as `top_k` and `seed`, are left out and
  [reported](../guides/api.md#sampling-and-output-length).
- Error handling and retryability are the same as `bedrock`'s. Like the
  other cloud adapters, it has been tested against stub HTTP servers
  only, not the live API.

## Tiered routes (cost-aware routing)

A route with `strategy: tiered` has no `chain`. Instead `tiers.cheap`
and `tiers.strong` name two chain routes in the same file, and a
`TierClassifier` (gateway-core, pure) picks one per request. The
default `HeuristicTierClassifier` looks at tool use, code fences, total
message length and conversation depth. `TierSelector` combines the
classifier with the `X-Aether-Tier` override and the route's `mode`:
`active` acts on the classifier, `shadow` always serves the strong tier
and only records the choice. A classifier exception counts as a strong
choice.

The decision is made in the proxy before quota, cache and routing: the
request's model becomes the chosen tier's alias, so the tier's chain,
breakers, failover, cache settings and pricing all apply unchanged. The
original alias is kept for the request log's `route_alias`, next to
`tier` and `tier_classified` (Flyway V13, SQLite lite schema 11).
See [usage](../guides/routing.md#cost-aware-tiered-routing) for configuration.

`ModelTierClassifier` (`classifier: {type: model, route, timeoutMs}`)
asks a chain route to answer `cheap` or `strong`. The parser creates it
unbound; the proxy binds a `TierModelClient` that calls the chat
completion use case, so the classifier stays in gateway-core with no
HTTP or provider dependency. The call runs on a virtual thread and is
abandoned after `timeoutMs`; a timeout, an error or an unclear answer
counts as a strong choice.

Estimated savings (`TierSavings`) price a cheap-tier request's usage at
the strong tier's first chain member and subtract what it cost, floored
at zero. The proxy reports it per request (`X-Aether-Tier-Savings-USD`,
kept on the request's cost outcome for receipts, and in a streamed
response's final `aether.tier_savings_usd`), in a per-route counter, in
the request log's `tier_savings_usd` column (Flyway V22, SQLite lite
schema 19), and in a `TierSavingsLedger` behind `GET /admin/costs`. The
ledger starts from `TierSavingsQueryPort`'s per-route totals over the
request log (rows with a tier and a savings figure, i.e. tiered requests a
provider served), so the totals survive a restart, and adds each new
request in memory, so the endpoint does not wait on the asynchronous log
writer.

The model classifier's own call is the caller's: the proxy reserves it
against the calling key's quota (a rejection skips the call, which counts
as a strong choice), reconciles it to the tokens used, and logs it as its
own request-log row under the caller's key and attribution with the
classifier route as `route_alias`.

`TieredRoutingSimulationExperimentTest` (gateway-bench experiment 9)
replays the benchmark corpus through the default heuristic classifier and
reports spend against the strong tier for three vendors' small and
frontier models.

## A/B routes

A route with `strategy: ab` has no `chain`. Its `arms` each name a chain
route in the same file with a `weight`. `AbAssigner` (gateway-core,
pure) hashes the A/B alias and a sticky value (API key, or session id
with `sticky: session`) with SHA-256 into a bucket in `[0, total
weight)` and returns the arm that owns that bucket, so assignment is
deterministic and needs no state. See
[ADR-017](../adr/017-ab-traffic-assignment.md).

Like tiering, the choice is made in the proxy before quota, cache and
routing: the request's model becomes the arm's route alias, and the A/B
alias is kept for the request log's `route_alias`, next to `ab_arm`
(Flyway V16, SQLite lite schema 13). See
[usage](../guides/routing.md#ab-traffic-split-between-routes) for configuration.

An arm may carry `prompt:` (a prompt-registry version or alias). The
proxy computes the arm before rendering `X-Aether-Prompt` and swaps the
reference's version for the arm's; because assignment is a pure hash it
agrees with the arm chosen for routing a moment later.

## Shadow mirroring

A chain route may carry `shadow: {route, percent, daily_budget_usd,
judge}` (`ShadowPolicy`, gateway-core). After the primary response is
built, `ShadowMirror` samples the request by hashing a fresh request id,
checks the day's shadow spend in `ShadowRecordPort` against the budget,
and on a virtual thread calls the candidate (and optionally the judge)
through the ordinary routing use case. Each call is priced like any
other and stored as a `ShadowRecord` (Flyway V30, SQLite lite schema
25); it never touches the caller's key quota, customer budget or the
request log. See [ADR-027](../adr/027-shadow-traffic.md) and
[usage](../guides/routing.md#shadow-traffic).

`GET /admin/experiments` reads per-arm totals from the request log
(`AbArmStatsQueryPort`) and per-route shadow totals from the shadow
records.

## Reload

`POST /admin/routes/reload` calls `RoutingPolicyRepository.reload()`,
which re-reads and re-parses the file and atomically swaps both the
route table and the constructed `ProviderAdapter` instances. In-flight
requests using the old policy snapshot are unaffected; new requests use
the reloaded policy immediately.
