---
title: Observability
description: "Dashboards, health checks, the metrics reference, OpenTelemetry GenAI traces, budget forecasts and audit export."
sidebar:
  order: 9
---

Grafana (`http://localhost:3000` under Docker Compose) ships with a pre-provisioned dashboard: request rate by route, p50/p95/p99 latency by provider, cache hit rate over time, cumulative spend vs. spend avoided, circuit breaker state timeline, in-flight streams, top API keys by cost, and error rate by provider. A "GenAI" row adds token usage by model and p50/p95/p99 GenAI operation duration from the `gen_ai_*` histograms. Prometheus (`http://localhost:9090`) scrapes `/actuator/prometheus` directly if you'd rather query the raw metrics yourself.

## Health checks

`GET /healthz` answers `200` with the plain-text body `ok` whenever the HTTP server is up. It checks nothing else and needs no API key. The gateway image's Docker `HEALTHCHECK` calls it.

`GET /actuator/health` is Spring Boot's health endpoint. It reports `UP` or `DOWN` from the registered health indicators (in full mode these include the Postgres and Redis connections) with details hidden. Its `/actuator/health/liveness` and `/actuator/health/readiness` groups are what the Kubernetes manifests probe; readiness turns `DOWN` as soon as graceful shutdown starts, so a draining pod leaves the Service before it stops accepting connections. Use `/healthz` for a simple "is the process serving" check and the actuator endpoints when the answer should depend on the gateway's state.

## Metrics reference

Every metric the gateway registers, as Prometheus names them at `/actuator/prometheus`. Timers are exported in seconds as `_seconds_count`, `_seconds_sum` and `_seconds_max`, plus quantiles or buckets where noted. Spring Boot's own JVM, HTTP server and process metrics are exported too and are not listed here.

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
| `aether_gateway_in_flight_streams` | gauge | none | Streaming responses currently open |
| `aether_gateway_pii_detections_total` | counter | `category`, `action` | PII values found, by category and the action taken |
| `aether_gateway_tool_result_injection_total` | counter | `rule`, `action` | Tool results that matched a prompt-injection rule |
| `aether_gateway_tool_result_classifier_total` | counter | `outcome` | Consultations of the optional tool-result classifier: `injection`, `clean`, `fail_open`, `fail_closed` |
| `aether_gateway_key_refusals_total` | counter | `reason` (`ip_not_allowed`, `key_paused_anomaly`) | Requests with a valid key refused before quota: outside the key's [IP allowlist](security.md#per-key-ip-allowlists), or the key is paused after a [spend anomaly](security.md#spend-anomaly-alerts) |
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

## OpenTelemetry GenAI traces

Every chat request produces a client span named `chat {model}` that follows the [OpenTelemetry GenAI semantic conventions](https://opentelemetry.io/docs/specs/semconv/gen-ai/): `gen_ai.operation.name`, `gen_ai.provider.name` (and the older `gen_ai.system`), `gen_ai.request.model`, `gen_ai.response.model`, `gen_ai.usage.input_tokens`, `gen_ai.usage.output_tokens`, `gen_ai.response.finish_reasons` and `gen_ai.request.temperature`. Aether adds `aether.cost_usd`, `aether.cache.status`, `aether.failover.attempt_count`, `aether.failover.chain` and `aether.status`. Each provider call the request made gets a child span, `attempt {provider}`, that starts when the call starts and ends when it ends, with `aether.failover.attempt` (1-based, counted across retries and failovers), `aether.upstream.model`, `aether.attempt.outcome` (`served`, `failed_over` or `failed`) and, for a failed attempt, `error.type`. Streamed responses take `gen_ai.response.finish_reasons` from the final chunk. `POST /v1/embeddings` produces an `embeddings {model}` span and input token usage.

The gateway also records the two GenAI client histograms, `gen_ai.client.token.usage` (tagged `gen_ai.token.type=input|output`) and `gen_ai.client.operation.duration`. Prometheus exposes them as `gen_ai_client_token_usage__token__*` (Micrometer appends the `{token}` unit) and `gen_ai_client_operation_duration_seconds_*`.

Spans are exported over OTLP only when you configure an endpoint. Spring Boot reads the standard variables, so no Aether-specific setting is needed:

```bash
OTEL_EXPORTER_OTLP_ENDPOINT=http://otel-collector:4318   # /v1/traces is appended
OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf                # or grpc
OTEL_EXPORTER_OTLP_HEADERS=x-api-key=secret
OTEL_TRACES_SAMPLER_ARG=0.1                              # sample 10%
OTEL_SDK_DISABLED=true                                   # switch tracing off entirely
```

With no endpoint set, no exporter is created and nothing leaves the process.

Prompt and completion text is **not** recorded by default. Set `AETHER_TELEMETRY_GENAI_CAPTURE_CONTENT=true` to add `gen_ai.input.messages` and `gen_ai.output.messages` to the span. Prompts often contain personal data, so only turn this on when your trace backend is cleared to hold it.

## Budget forecasts and alerts

For each API key the gateway projects month-end usage from the month-to-date rate: `projected = to_date × (seconds in the month ÷ seconds elapsed)`, in UTC. It does this for tokens and for spend, and compares the projection against the key's `monthly_token_budget` and `monthly_usd_budget`, whichever are set.

```bash
curl -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY" http://localhost:8080/admin/keys/$KEY_ID/forecast
```

```json
{"key_id": "…", "month": "2026-11", "as_of": "2026-11-16T00:00:00Z", "elapsed_fraction": 0.5,
 "tokens_to_date": 6000, "projected_tokens": 12000, "token_budget": 10000,
 "token_utilization": 0.6, "projected_token_utilization": 1.2,
 "cost_to_date_usd": 3.0, "projected_cost_usd": 6.0, "projected_to_exceed_budget": true}
```

Alerts fire when usage crosses a threshold percentage of either budget, and when the projection exceeds a budget. Each alert fires at most once per key per calendar month. In full mode Redis holds that record; in lite mode it is kept in memory, so a restart can repeat an alert. If every delivery attempt fails, the record is released and the next pass tries again. Alerting runs on a background schedule and never touches the request path.

| Variable | Default | Meaning |
|---|---|---|
| `AETHER_BUDGET_ALERTS_WEBHOOK_URLS` | *(none)* | Comma-separated URLs that receive a JSON payload (`event`, `alert`, `kind`, `threshold_percent`, `key_id`, `month`, usage and budget figures) |
| `AETHER_BUDGET_ALERTS_SLACK_WEBHOOK_URLS` | *(none)* | Comma-separated Slack-compatible incoming-webhook URLs (`{"text": …}`) |
| `AETHER_BUDGET_ALERTS_THRESHOLDS` | `50,80,100` | Percentages of budget that trigger an alert |
| `AETHER_BUDGET_ALERTS_FORECAST_ALERT` | `true` | Also alert when the month-end projection exceeds a budget |
| `AETHER_BUDGET_ALERTS_INTERVAL` | `PT5M` | How often thresholds are evaluated |
| `AETHER_BUDGET_ALERTS_MAX_ATTEMPTS` / `_BACKOFF` | `4` / `PT1S` | Delivery retries per webhook. The backoff doubles each retry |

Alerting is off until at least one webhook URL is configured. Webhook URLs go through the same SSRF check as provider base URLs: only `http`/`https` are accepted, a host that resolves to a private, loopback or link-local address stops the gateway at startup, and redirects are never followed.

## Audit export to object storage or OTLP

The gateway can copy every logged chat and embeddings request to object storage as a tamper-evident audit trail, or send it as OTLP log records. `AETHER_AUDIT_SINK` picks one destination: `s3` (any S3-compatible store: AWS S3, MinIO, Ceph, R2 and similar; the default), `gcs` (Google Cloud Storage), `azure-blob` (Azure Blob Storage) or `otlp` (an OpenTelemetry Collector or any OTLP/HTTP logs endpoint). It works the same in full and lite mode and is off by default. See ADR-013 and ADR-029 for the design.

Each record carries request metadata only: API key id, route, provider, upstream model, input and output tokens, cost and savings, latency, attempt count, failover chain, status and error code (including quota, session and PII-block refusals), session id and cache status. Raw API keys and provider credentials are never exported.

Records are written as JSON Lines, one file per hour (or sooner once a file reaches the record limit), under `<prefix>/<instance>/<process start>/yyyy/MM/dd/HH/<sequence>.jsonl`. The first line of a file is a header naming the previous file's SHA-256; the last line is a trailer with the record count and the SHA-256 of every byte above it. The same two hashes are set as object metadata: `x-amz-meta-sha256` and `x-amz-meta-previous-sha256` on S3, `sha256` and `previous-sha256` on GCS, `sha256` and `previous_sha256` on Azure Blob. The first file of a chain links to 64 zeros. To verify a chain, list one process-start prefix in key order, recompute each file's hash, compare it with the trailer, and check that each header names the previous file's hash. A missing, edited or reordered file breaks the chain.

Prompt and response bodies are left out unless a key is listed in `AETHER_AUDIT_CAPTURE_BODIES_FOR_KEYS`. For those keys the bodies are always passed through PII redaction with every category enabled before they are written, whatever the key's own PII policy is, so the export holds placeholders such as `[EMAIL_1]` and never the original values. Streamed responses and embeddings inputs are not captured.

Export runs on a background thread with a bounded buffer and never delays or fails a request. Uploads are retried with exponential backoff. If the buffer is full or every attempt fails, the records are dropped and counted: watch `aether_audit_records_failed_total` (`reason="buffer_full"` or `"upload"`) next to `aether_audit_records_exported_total`.

| Variable | Default | Meaning |
|---|---|---|
| `AETHER_AUDIT_ENABLED` | `false` | Turns audit export on |
| `AETHER_AUDIT_S3_ENDPOINT` | *(required)* | `http`/`https` endpoint, for example `https://s3.eu-west-1.amazonaws.com` or `http://minio:9000`. Requests are path-style |
| `AETHER_AUDIT_S3_REGION` | `us-east-1` | SigV4 signing region |
| `AETHER_AUDIT_S3_BUCKET` | *(required)* | Destination bucket. It must already exist |
| `AETHER_AUDIT_S3_ACCESS_KEY_ID` / `_SECRET_ACCESS_KEY` | *(required)* | Credentials with `s3:PutObject` on the bucket |
| `AETHER_AUDIT_S3_SESSION_TOKEN` | *(none)* | For temporary credentials |
| `AETHER_AUDIT_SINK` | `s3` | `s3`, `gcs`, `azure-blob` or `otlp` |
| `AETHER_AUDIT_GCS_BUCKET` | *(required for gcs)* | Destination bucket. It must already exist. Needs `storage.objects.create` |
| `AETHER_AUDIT_GCS_AUTH` / `_ENDPOINT` | `adc` / `https://storage.googleapis.com` | `adc` uses the Google credential chain below; `none` sends no token, for emulators such as fake-gcs-server |
| `AETHER_AUDIT_AZURE_ACCOUNT` / `_CONTAINER` / `_ACCOUNT_KEY` | *(required for azure-blob)* | Storage account, existing container and base64 account key (Shared Key) |
| `AETHER_AUDIT_AZURE_ENDPOINT` | `https://<account>.blob.core.windows.net` | Override for Azurite or sovereign clouds |
| `AETHER_AUDIT_OTLP_ENDPOINT` | *(required for otlp)* | Full logs URL, for example `http://otel-collector:4318/v1/logs` |
| `AETHER_AUDIT_OTLP_HEADERS` | *(none)* | Comma-separated `name=value` request headers, for example `authorization=Bearer ...`. Values are never logged |
| `AETHER_AUDIT_OTLP_MAX_BATCH` | `512` | Records per OTLP request |
| `AETHER_AUDIT_PREFIX` | `audit` | Key prefix |
| `AETHER_AUDIT_INSTANCE_ID` | host name | Separates the chains of different replicas |
| `AETHER_AUDIT_MAX_RECORDS_PER_FILE` | `10000` | Seals a file early once it holds this many records |
| `AETHER_AUDIT_BUFFER_CAPACITY` | `10000` | Records held in memory waiting to be written |
| `AETHER_AUDIT_MAX_ATTEMPTS` / `_BACKOFF` | `4` / `PT1S` | Upload retries per file. The backoff doubles each retry |
| `AETHER_AUDIT_CAPTURE_BODIES_FOR_KEYS` | *(none)* | Comma-separated API key ids whose redacted prompt and response bodies are exported |

The gateway starts a new chain each time it starts and never deletes exported objects. Set retention with bucket lifecycle rules, and use S3 Object Lock, GCS bucket retention policies or Azure immutable storage if the files must be write-once. Records still in the buffer when the process is killed without a graceful shutdown are lost.

With `AETHER_AUDIT_SINK=otlp`, records are batched (up to `AETHER_AUDIT_OTLP_MAX_BATCH`, or whatever has arrived after a second) and posted as OTLP/HTTP JSON. Each record is one log record with resource attributes `service.name=aether-gateway` and `service.instance.id`, attributes `event.name=aether.audit.request`, `aether.audit.id`, `aether.audit.route`, `aether.audit.provider`, `aether.audit.model` and `aether.audit.status`, and the same JSON line as the object-storage files as its body. OTLP has no files, so there is no checksum chain; retention and tamper evidence are the job of the log store behind the collector. Retries, dropping and the metrics above work the same as for object storage.
