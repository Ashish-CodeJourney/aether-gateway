---
title: Observability
description: "Dashboards, health checks, the metrics reference, OpenTelemetry GenAI traces, budget forecasts and audit export."
sidebar:
  order: 9
---

Watch the gateway: health checks, Prometheus metrics, OpenTelemetry traces, budget forecasts and a tamper-evident audit export.

Under Docker Compose, Grafana (`http://localhost:3000`) ships a dashboard (request rate, latency percentiles, cache hit rate, spend vs. spend avoided, breaker state, in-flight streams, top keys by cost, errors, and a GenAI row of token usage and operation duration). Prometheus (`http://localhost:9090`) scrapes `/actuator/prometheus`.

## Health checks

[Stable](feature-status.md#stable)

| Endpoint | Use |
|---|---|
| `GET /healthz` | `200 ok` whenever the HTTP server is up. Checks nothing else, needs no key. Used by the image's Docker `HEALTHCHECK` |
| `GET /actuator/health` | `UP`/`DOWN` from health indicators (Postgres and Redis in full mode), details hidden |
| `/actuator/health/liveness`, `/actuator/health/readiness` | Kubernetes probes. Readiness turns `DOWN` as soon as graceful shutdown starts, so a draining pod leaves the Service first |
| `GET /actuator/health/semantic-cache` | Whether the semantic cache's [embedding model](production.md#the-embedding-model) is loaded. Always `UP`, so it never fails a probe; the answer is in `details.state`: `ready`, `loading`, `unavailable` (not loaded, retrying), `refused` (a file failed its checksum, not retrying) or `disabled` (lite mode, or `AETHER_CACHE_SEMANTIC_ENABLED=false`) |

## Metrics reference

[Stable](feature-status.md#stable)

Every Aether metric at `/actuator/prometheus`. Timers export `_seconds_count`, `_seconds_sum` and `_seconds_max`, plus quantiles or buckets where noted. Spring Boot's JVM, HTTP and process metrics are not listed.

| Prometheus name | Type | Labels | Meaning |
|---|---|---|---|
| `aether_gateway_requests_total` | counter | `provider`, `model`, `route`, `cache_outcome`, `status` | Completed chat requests |
| `aether_gateway_request_duration_seconds` | timer (p50, p95, p99 quantiles) | `provider`, `model`, `route`, `cache_outcome`, `status` | End-to-end request latency |
| `aether_gateway_input_tokens_total` | counter | `provider`, `model`, `route`, `cache_outcome`, `status` | Input tokens billed |
| `aether_gateway_output_tokens_total` | counter | `provider`, `model`, `route`, `cache_outcome`, `status` | Output tokens billed |
| `aether_gateway_cost_usd_total` | counter | `provider`, `model`, `api_key` | Spend in USD from `cost-model.yaml` |
| `aether_gateway_savings_usd_total` | counter | `provider`, `model`, `api_key` | Spend avoided by gateway cache hits |
| `aether_gateway_provider_cache_savings_usd_total` | counter | `provider`, `model`, `api_key` | Spend avoided by provider prompt caching |
| `aether_gateway_provider_cache_read_tokens_total` | counter | `provider`, `model`, `route`, `cache_outcome`, `status` | Input tokens the provider read from its prompt cache |
| `aether_gateway_provider_cache_write_tokens_total` | counter | `provider`, `model`, `route`, `cache_outcome`, `status` | Input tokens the provider wrote to its prompt cache |
| `aether_gateway_unpriced_requests_total` | counter | `provider`, `model` | Requests served by a model with no price in `cost-model.yaml` |
| `aether_gateway_breaker_state` | gauge | `provider`, `model`, `state` (`CLOSED`, `OPEN`, `HALF_OPEN`) | `1` for the circuit breaker's current state, `0` for the others. Refreshed every 5 seconds |
| `aether_gateway_provider_credentials_missing` | gauge | `provider` | `1` while the gateway has [no credentials](providers.md#missing-credentials) for the provider, `0` once it has. A provider gets a series the first time its credentials are found missing. Refreshed every 5 seconds |
| `aether_gateway_provider_auth_failures_total` | counter | `provider` | Calls in which a provider refused [the gateway's own credentials](routing.md#when-a-provider-refuses-the-gateways-key). A caller's own key that is refused is not counted |
| `aether_gateway_provider_address_unverified` | gauge | `provider` | `1` while the provider is not called because its host [has not resolved or resolves to an address the gateway may not open](providers.md#when-a-provider-host-does-not-resolve), `0` once its addresses pass the check. A provider gets a series the first time this happens. Refreshed every 5 seconds |
| `aether_gateway_provider_passed_over_total` | counter | `provider` | Chat and embeddings requests taken to another provider because this one had [asked an earlier request to come back later](routing.md#when-a-provider-says-how-long-to-wait) |
| `aether_gateway_in_flight_streams` | gauge | none | Streaming responses currently open |
| `aether_gateway_pii_detections_total` | counter | `category`, `action` | PII values found, by category and the action taken |
| `aether_gateway_tool_result_injection_total` | counter | `rule`, `action` | Tool results that matched a prompt-injection rule |
| `aether_gateway_tool_result_classifier_total` | counter | `outcome` | Consultations of the optional tool-result classifier: `injection`, `clean`, `fail_open`, `fail_closed` |
| `aether_gateway_key_refusals_total` | counter | `reason` (`ip_not_allowed`, `key_paused_anomaly`) | Requests with a valid key refused before quota: outside the key's [IP allowlist](security.md#per-key-ip-allowlists), or the key is paused after a [spend anomaly](security.md#spend-anomaly-alerts) |
| `aether_gateway_quota_settle_failures_total` | counter | `what` (`tokens`, `concurrency_slot`, `customer_budget`, `late_usage`, `renewal`) | Times the quota of [a request that had ended](api.md#requests-that-end-early) could not be settled as it should. For the first three the store failed: a slot or a customer-budget hold then [ages out at its deadline](api.md#requests-that-end-early), but tokens stay counted against the key's month. This includes what a refused request may have taken from a store that did not answer, once giving it back has failed for over a minute. It can count too many: if only the store's answer was lost, what is counted here was given back after all. `late_usage` is [usage reported too late](#abandoned-requests). `renewal` is not about a request that had ended: a round of renewing what running requests hold broke off with an unexpected error. The next round tries again; if it keeps growing, their slots and customer-budget holds stop counting |
| `aether_gateway_quota_oldest_hold_seconds` | gauge | | How long ago the oldest request that still holds quota on this replica reserved it, `0` without any. It follows your longest-running request. One that keeps growing past any request you expect means a hold that nothing settled: its concurrency slot stays taken until the replica restarts |
| `aether_gateway_spend_anomalies_total` | counter | `action` (`alert`, `block`) | [Spend anomalies](security.md#spend-anomaly-alerts) detected |
| `aether_gateway_policy_matches_total` | counter | `rule`, `outcome` | Requests a policy rule denied (`deny`), would have denied in dry-run (`would_deny`) or changed (`force`) |
| `aether_gateway_canary_leaks_total` | counter | `route`, `action` (`flag`, `block`) | Responses that revealed the route's [canary marker](security.md#canary-tokens-system-prompt-leakage) |
| `aether_gateway_mcp_tool_calls_total` | counter | `server`, `tool`, `outcome` | MCP `tools/call` requests (`ok`, `tool_error`, `denied`, `upstream_error`, `rate_limited`, `response_too_large`, `pii_blocked`) |
| `aether_gateway_mcp_tool_call_duration_seconds` | timer | `server`, `outcome` | MCP `tools/call` latency |
| `aether_gateway_payload_trimmed_bytes_total` | counter | none | Bytes of old tool results removed by payload limits in `trim` mode |
| `aether_gateway_optimisations_applied_total` | counter | `step` (`output_cap`, `whitespace`, `dedupe_system`, `compact_tool_schemas`) | Requests a cost-optimisation step changed |
| `aether_gateway_optimisation_tokens_saved_total` | counter | `step` | Estimated prompt tokens the step removed (characters / 4, before minus after; always 0 for `output_cap`, which bounds output instead) |
| `aether_gateway_session_rejections_total` | counter | `reason` (`session_budget_exceeded`, `session_turn_limit`, `run_budget_exceeded`, `run_step_limit`, `tool_loop_detected`, `session_store_unavailable`) | Agent-session turns refused |
| `aether_gateway_tier_decisions_total` | counter | `route`, `classified`, `tier`, `source` | Tiered-routing decisions |
| `aether_gateway_semantic_cache_state` | gauge | `state` (`ready`, `loading`, `unavailable`, `refused`, `disabled`) | `1` for the current state of the semantic cache's [embedding model](production.md#the-embedding-model), `0` for the others. Alert on `unavailable` or `refused` staying at `1` |
| `aether_gateway_cache_verifications_total` | counter | `route`, `outcome` (`confirmed`, `rejected`, `timeout`, `error`) | [Cache judge](caching.md#verified-semantic-cache) verdicts on semantic near-matches |
| `aether_gateway_cache_verification_duration` | timer | `route` | Cache judge latency |
| `aether_gateway_tier_savings_usd_total` | counter | `route` | Estimated USD tiered routes saved against always using the strong tier |
| `aether_gateway_ab_assignments_total` | counter | `route`, `arm` | A/B route assignments |
| `aether_gateway_shadow_requests_total` | counter | `route`, `outcome` | Shadow mirrors of a route's requests: `ok`, `error`, `skipped_budget` (the route's daily shadow budget is spent) or `dropped` |
| `aether_gateway_shadow_cost_usd_total` | counter | `route` | Spend on a route's shadow and judge calls, charged to its shadow budget |
| `aether_gateway_feature_requests_total` | counter | `feature` | Requests sent with `X-Aether-Feature-Id` |
| `aether_gateway_feature_cost_usd_total` | counter | `feature` | Cost in USD of requests sent with `X-Aether-Feature-Id` |
| `aether_gateway_batches_created_total` | counter | `provider` | Batches submitted to a provider's batch API |
| `aether_gateway_batches_settled_total` | counter | `provider`, `status` | Batches that ended and were settled against their key's budget, by final status |
| `aether_gateway_batch_tokens_total` | counter | `provider`, `direction` (`input`, `output`) | Tokens used by settled batches |
| `aether_gateway_batch_cost_usd_total` | counter | `provider` | Cost in USD of settled batches at batch prices |
| `aether_audit_records_exported_total` | counter | none | Records written to the audit bucket |
| `aether_audit_records_failed_total` | counter | `reason` (`upload`, `buffer_full`) | Audit records dropped |
| `gen_ai_client_operation_duration_seconds` | timer (histogram buckets) | `gen_ai_operation_name`, `gen_ai_provider_name`, `gen_ai_request_model`, `gen_ai_response_model`, `error_type` | OpenTelemetry GenAI operation duration |
| `gen_ai_client_token_usage__token_` | distribution summary (histogram buckets) | `gen_ai_operation_name`, `gen_ai_provider_name`, `gen_ai_request_model`, `gen_ai_response_model`, `gen_ai_token_type` | OpenTelemetry GenAI token usage per operation (`input`, and `output` for chat) |

The audit counters exist only when audit export is enabled.

## Abandoned requests

A request whose client disconnects has a request-log row with `status` `CANCELLED`:

- **Before any answer**, `error_code` is `request_cancelled` and `attempt_count` says how many [calls had reached a provider](routing.md#attempt-counts), `0` if it left earlier. Cost and tokens are zero, unless the provider still reported usage for the call.
- **In the middle of a stream**, `error_code` is `request_cancelled` too, and the row has the usage reported so far, or else the pre-request estimate.

This includes a request whose client left while its quota was being reserved: whatever the reservation took is given back. Only a request abandoned earlier, before the gateway began to reserve quota for it (while its key was being looked up, for example), has no row. It has reserved nothing.

A provider call whose client has left is cancelled and has one second to end. After that the key's quota is given back in full without it. If the call still reports usage later, the row and the cost metrics have it, but the key's token budget does not; `aether_gateway_quota_settle_failures_total{what="late_usage"}` counts these.

## OpenTelemetry GenAI traces

[Beta](feature-status.md#beta) · OTLP export is not tested against a collector.

Each chat request produces a client span `chat {model}` following the [OpenTelemetry GenAI semantic conventions](https://opentelemetry.io/docs/specs/semconv/gen-ai/), with child spans `attempt {provider}` per provider call, and one for each provider passed over (its `error.type` says why, such as `circuit_open`). `POST /v1/embeddings` produces an `embeddings {model}` span.

| Span | Attributes |
|---|---|
| `chat {model}` | `gen_ai.operation.name`, `gen_ai.provider.name` (and older `gen_ai.system`), `gen_ai.request.model`, `gen_ai.response.model`, `gen_ai.usage.input_tokens`, `gen_ai.usage.output_tokens`, `gen_ai.response.finish_reasons` (from the final chunk when streamed), `gen_ai.request.temperature`, plus `aether.cost_usd`, `aether.cache.status`, `aether.failover.attempt_count`, `aether.failover.chain`, `aether.status`. `attempt_count` is the [number of calls made to providers](routing.md#attempt-counts), so it can be lower than the number of `attempt` spans |
| `attempt {provider}` | `aether.failover.attempt` (1-based, across retries and failovers), `aether.upstream.model`, `aether.attempt.outcome` (`served`, `failed_over`, `failed`), `error.type` on failure |

The histograms `gen_ai.client.token.usage` (`gen_ai.token.type=input|output`) and `gen_ai.client.operation.duration` appear in Prometheus as `gen_ai_client_token_usage__token__*` and `gen_ai_client_operation_duration_seconds_*`.

The gateway makes no span for the HTTP call to a provider. With the OpenTelemetry Java agent attached, the agent's spans for those calls belong to the trace of the client's request, on every retry and failover, and the provider receives its `traceparent`.

Spans are exported over OTLP only when an endpoint is set (standard Spring Boot variables); otherwise nothing leaves the process:

```bash
OTEL_EXPORTER_OTLP_ENDPOINT=http://otel-collector:4318   # /v1/traces is appended
OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf                # or grpc
OTEL_EXPORTER_OTLP_HEADERS=x-api-key=secret
OTEL_TRACES_SAMPLER_ARG=0.1                              # sample 10%
OTEL_SDK_DISABLED=true                                   # switch tracing off
```

Prompt and completion text is **not** recorded unless `AETHER_TELEMETRY_GENAI_CAPTURE_CONTENT=true` (adds `gen_ai.input.messages` / `gen_ai.output.messages`). Only enable it if your trace backend may hold personal data.

## Budget forecasts and alerts

[Stable](feature-status.md#stable) for forecasts · [Beta](feature-status.md#beta) for alerts: delivery is tested against a stub webhook.

Per key, the gateway projects month-end tokens and spend from the month-to-date rate (`projected = to_date × seconds in month ÷ seconds elapsed`, UTC) and compares them to `monthly_token_budget` and `monthly_usd_budget`.

```bash
curl -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY" http://localhost:8080/admin/keys/$KEY_ID/forecast
```

```json
{"key_id": "…", "month": "2026-11", "as_of": "2026-11-16T00:00:00Z", "elapsed_fraction": 0.5,
 "tokens_to_date": 6000, "projected_tokens": 12000, "token_budget": 10000,
 "token_utilization": 0.6, "projected_token_utilization": 1.2,
 "cost_to_date_usd": 3.0, "projected_cost_usd": 6.0, "projected_to_exceed_budget": true}
```

Alerts fire when usage crosses a threshold (`AETHER_BUDGET_ALERTS_THRESHOLDS`, default `50,80,100`) or the projection exceeds a budget, at most once per key per month (recorded in Redis; in memory in lite mode, so a restart can repeat one). Failed deliveries release the record for the next pass. Alerting runs in the background and is off until a webhook is set:

```bash
AETHER_BUDGET_ALERTS_WEBHOOK_URLS=https://hooks.example.com/aether        # JSON payload
AETHER_BUDGET_ALERTS_SLACK_WEBHOOK_URLS=https://hooks.slack.com/services/... # {"text": ...}
```

Webhook URLs get the provider SSRF check: `http`/`https` only, a private, loopback or link-local host stops startup, redirects are not followed. All settings: [Budget alerts](../configuration.md#budget-alerts).

## Audit export to object storage or OTLP

[Beta](feature-status.md#beta) · S3 is tested against MinIO; Google Cloud Storage and Azure Blob against emulators.

Copies every logged chat and embeddings request to object storage as a tamper-evident trail, or sends it as OTLP logs. Off by default; same in full and lite mode (ADR-013, ADR-029).

```bash
AETHER_AUDIT_ENABLED=true
AETHER_AUDIT_SINK=s3            # s3 (any S3-compatible, default), gcs, azure-blob or otlp
AETHER_AUDIT_S3_ENDPOINT=https://s3.eu-west-1.amazonaws.com
AETHER_AUDIT_S3_BUCKET=my-audit-bucket   # must exist; needs s3:PutObject
AETHER_AUDIT_S3_ACCESS_KEY_ID=...
AETHER_AUDIT_S3_SECRET_ACCESS_KEY=...
```

Every sink's settings are in [Audit export](../configuration.md#audit-export).

- **Contents.** Metadata only: key id, route, provider, upstream model, tokens, cost and savings, latency, attempts, failover chain, status and error code (including quota, session and PII-block refusals), session id, cache status. Raw keys and provider credentials are never exported.
- **Bodies.** Only for key ids in `AETHER_AUDIT_CAPTURE_BODIES_FOR_KEYS`, always redacted with every PII category enabled (whatever the key's own policy). Streamed responses and embeddings inputs are not captured.
- **Files.** JSON Lines, one per hour (or at `AETHER_AUDIT_MAX_RECORDS_PER_FILE`), at `<prefix>/<instance>/<process start>/yyyy/MM/dd/HH/<sequence>.jsonl`.
- **Hash chain.** A file's first line names the previous file's SHA-256 (64 zeros for the first); its last line holds the record count and the SHA-256 of everything above. The same hashes are object metadata (`x-amz-meta-sha256`/`x-amz-meta-previous-sha256` on S3, `sha256`/`previous-sha256` on GCS, `sha256`/`previous_sha256` on Azure). To verify, list one process-start prefix in order, recompute each hash, compare with the trailer and the next header. A missing, edited or reordered file breaks the chain. Each start begins a new chain.
- **OTLP.** Records are batched (`AETHER_AUDIT_OTLP_MAX_BATCH`, or after one second) as OTLP/HTTP JSON log records: resource `service.name=aether-gateway`, `service.instance.id`; attributes `event.name=aether.audit.request`, `aether.audit.id`, `.route`, `.provider`, `.model`, `.status`; body is the JSON line. No checksum chain: tamper evidence is the log store's job.
- **Delivery.** A background thread with a bounded buffer; never delays or fails a request. Uploads retry with backoff; when the buffer is full or retries run out, records are dropped and counted in `aether_audit_records_failed_total` (`buffer_full`, `upload`). Records still buffered on an ungraceful kill are lost.
- **Retention.** Exported objects are never deleted. Use lifecycle rules, and S3 Object Lock, GCS retention policies or Azure immutable storage for write-once.
