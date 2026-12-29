---
title: "GenAI telemetry and budget alerts"
---

This doc covers two features that build on the existing observability and quota modules:

1. OpenTelemetry GenAI spans and histograms for every chat and embeddings request.
2. Month-end budget forecasts per API key, plus threshold alerts delivered by webhook.

Configuration and examples are in [usage](/docs/guides/observability/#opentelemetry-genai-traces). This page explains how they are built and why.

## GenAI telemetry

### Flow

```mermaid
flowchart LR
    C[ChatCompletionController<br/>recordObservability] -->|GenAiOperation| P[GenAiTelemetryPort]
    P --> A[MicrometerGenAiTelemetry]
    A -->|spans| T[Micrometer Tracer<br/>OTel bridge]
    A -->|histograms| M[MeterRegistry<br/>Prometheus]
    T -->|OTLP, only if OTEL_EXPORTER_OTLP_* set| X[(Collector)]
```

- `GenAiOperation` (gateway-core) is an immutable record of one finished request: models, token counts, finish reasons, temperature, cost, cache status, failover chain, status and duration.
- `GenAiAttributes` (gateway-core) maps it to semantic-convention attributes with pure functions. Missing values are left out rather than sent as blanks. Message content is added only when capture is switched on.
- `MicrometerGenAiTelemetry` (gateway-observability) builds the spans through the Micrometer Tracing API, which is the Spring Boot 4 way to reach OpenTelemetry. It also records `gen_ai.client.token.usage` and `gen_ai.client.operation.duration` with the bucket boundaries the semantic conventions recommend. Spans and metrics run in separate guards, so a failure in one does not drop the other, and neither can throw into the request path.
- `recordObservability` in the controller already handles every way a request can end (quota rejection, cache hit, provider success or failure, stream completed, cancelled or failed). Hooking in there gives one GenAI record per request with no extra branches.

### Span shape

The parent span is `chat {request model}`, kind `CLIENT`. When the controller dispatches to a provider it opens the span live (`GenAiTelemetryPort.start`) and ends it in `recordObservability`. Requests that never reach a provider (rejections, cache hits) still go through `record`, which backdates the start by the measured duration.

Each provider call becomes a child span `attempt {provider}` with its own start and end. The live request span is passed to the router as a `ProviderAttemptObserver` (gateway-core port) through `ChatCompletionUseCase.complete(request, attempts)` and `ChatStreamUseCase.stream(request, attempts)`. `ResilientRouter` calls `started` just before each provider call and `ended` as soon as its outcome is known, so a failed attempt's span always ends before the next attempt's span starts. When only providers that are yet to be built are left for a strict request, the router reports the end once it knows whether another provider follows, with `endedEarlier` and the time that has passed; the span still ends when the attempt did. The router depends only on the port; Micrometer stays in gateway-observability.

Outcomes:

- `served`: the provider answered (for a stream, it completed or the client cancelled after the first chunk).
- `failed_over`: a retryable failure, a circuit breaker rejection (`circuit_open`), a full bulkhead (`bulkhead_full`), a provider passed over because it had asked an earlier request to come back later (`waiting_retry_after`), or one that was built for this strict request and turned out to ignore a parameter of it (`would_ignore_parameter`), with the gateway trying again.
- `failed`: a terminal provider error, a failure after a stream's first chunk, or the last retryable failure of the last chain member or of an exhausted timeout budget.

`error.type` carries the provider error code (or the exception's simple name) on every non-served attempt. A member skipped by its breaker or bulkhead, or passed over as `waiting_retry_after` or `would_ignore_parameter`, has a span too, streamed or not.

Streamed responses take `gen_ai.response.finish_reasons` from the last chunk that carried a finish reason.

### Embeddings

`EmbeddingsController` records an `embeddings {request model}` operation through the same port for every outcome. Token usage records the input type only, since embeddings have no output tokens.

### Export

`spring-boot-micrometer-tracing-opentelemetry` with `opentelemetry-exporter-otlp`. Spring Boot 4.1 maps the standard `OTEL_*` variables onto its own properties (`OpenTelemetryEnvironmentVariableEnvironmentPostProcessor`). The OTLP span exporter bean exists only when `management.opentelemetry.tracing.export.otlp.endpoint` is set, so with no configuration spans are created and then dropped locally. `LiteModeContextTest` checks that no exporter bean exists by default. The OTLP *metrics* registry is left out on purpose: metrics stay on Prometheus, and that registry would otherwise push to `localhost:4318` on a timer.

`gen_ai.provider.name` and the older `gen_ai.system` are both emitted, so backends on either version of the conventions can read the provider.

## Budget forecasting and alerts

### Forecast arithmetic

`BudgetForecaster` (gateway-core) is pure. It takes month-to-date usage, the key's budgets and an `Instant`:

```
elapsed   = seconds from the first of the month (UTC) to now
total     = seconds in that calendar month
projected = to_date × total ÷ elapsed     (to_date when elapsed = 0)
```

Tokens are rounded half-up to a whole token. Spend is kept as `BigDecimal` at 6 decimal places. Utilisation is reported only for budgets that are set and above zero.

The projection is linear on purpose. It is easy to explain to an operator ("at this month's rate you finish at X"), and it needs nothing beyond what `UsageQueryPort` already returns. At the very start of a month it swings a lot; the threshold alerts are based on actual usage, so they are not affected.

### Alert policy

`BudgetAlertPolicy` (gateway-core) turns a forecast into zero or more `BudgetAlert`s:

- `usage-{p}` for each configured percentage `p` that actual usage has reached (`>=`) on either budget. The comparison is integer or `BigDecimal` arithmetic (`used × 100 >= p × budget`), so there is no floating-point edge at exactly 80%.
- `forecast-exceeds` when the projection is strictly above either budget, if enabled.

### Delivery

```mermaid
sequenceDiagram
    participant S as BudgetAlertScheduler (@Scheduled)
    participant F as BudgetForecastService
    participant D as BudgetAlertDedupePort
    participant N as WebhookBudgetAlertNotifier
    S->>F: evaluateAlerts()
    F->>F: forecastAll() from ApiKeyAdminPort + UsageQueryPort
    loop each alert from the policy
        F->>D: markFired(key, month, alertId)
        alt first time this month
            F->>N: deliver(alert)
            alt every target failed after retries
                F->>D: release(key, month, alertId)
            end
        end
    end
```

- **Dedupe.** `RedisBudgetAlertDedupe` uses `SET NX` on `q:alert:{key}:{yyyyMM}:{alertId}` with a 40-day TTL, so replicas agree on what has fired and the keys expire by themselves. Lite mode uses `InMemoryBudgetAlertDedupe`, or `SqliteBudgetAlertDedupe` in durable lite mode (`AETHER_LITE_DATA_DIR`), which keeps markers across restarts and prunes months before the previous one. All three pass the same `BudgetAlertDedupeContract`. Marking happens *before* delivery, so two replicas cannot both send. Releasing on failure means a webhook outage delays an alert instead of losing it.
- **Webhooks.** Generic targets get a flat JSON document. Slack targets get `{"text": …}`, which Slack, Mattermost, Rocket.Chat and Teams' Slack-compatible endpoints all accept. Each target is retried up to `max-attempts` times with doubling backoff, and only a 2xx counts as delivered. One failing target does not stop delivery to the others.
- **SSRF.** Webhook URLs are checked when the gateway starts. The check uses the same `ProviderBaseUrlValidator` as provider base URLs (every resolved address must be public) and also requires `http`/`https`. A bad URL stops startup. `JdkHttpWebhookTransport` never follows redirects, so a public endpoint cannot redirect to `169.254.169.254`.
- **Request path isolation.** Alerting runs only on the scheduler thread. Every failure (usage query, dedupe, notifier) is caught and logged. Forecasts are read through the admin API on the virtual-thread scheduler.

## Testing and mutation report

The project has no PIT setup, so mutation testing was done by hand. A script applied one source mutation at a time, ran the relevant test classes, and restored the file. Results:

| Area | Mutants | Killed at first run | Survivors (then killed by a new test) |
|---|---|---|---|
| `BudgetForecaster` / `BudgetForecast` | 8 | 7 | `HALF_UP` to `DOWN` rounding of projected tokens: added `roundsProjectedTokensHalfUpToAWholeToken` |
| `BudgetAlertPolicy` | 8 | 7 | `> 0` to `>= 0` on the USD projection: added `aUsdProjectionLandingExactlyOnBudgetDoesNotFireTheForecastAlert` |
| `GenAiAttributes` | 3 | 3 | none |
| `WebhookBudgetAlertNotifier` / transport | 8 | 7 | linear instead of doubling backoff: added `doublesTheBackoffOnEveryRetry` |
| `BudgetForecastService` | 5 | 5 | none |
| `MicrometerGenAiTelemetry` | 3 | 3 | none |

All 35 mutants are now killed.

## Gaps

- Embeddings requests have no per-attempt child spans; `ResilientEmbeddingRouter` does not take an attempt observer yet.
- A chat request whose provider call throws an unexpected exception (rather than returning a `ProviderError`) leaves its live request span unended, so the tracer drops it. Its attempt span is still ended as `failed`.
- `gen_ai.client.token.usage` is exported to Prometheus as `gen_ai_client_token_usage__token__*` because Micrometer appends the `{token}` unit to the name.
- In-memory lite mode keeps dedupe in memory: a restart can send an alert again within the same month. Durable lite mode does not have this problem.
