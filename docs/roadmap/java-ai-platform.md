---
title: "Java AI platform roadmap and Phase 0 baseline"
---

Status: Phase 0 (audit and baseline), 2026-12-10, against `trunk` at `4a51db87`
(baseline build run at `ad05fed2`; the commits since then touch docs only). Owner decisions in section 11.
Direction: make Aether the production infrastructure for Java AI applications,
with **Aether TestKit** (deterministic testing for AI apps in Java) as the flagship.
This document is an audit plus a plan. It changes no code.

## 1. Module map

Gradle build under `aether-gateway/` (`settings.gradle.kts`), Java 25 toolchain,
Spring Boot BOM 4.1.0, Spring AI BOM 2.0.0, Testcontainers BOM 2.0.5 (`build.gradle.kts`).

| Module | Role | Internal deps (main) | Published |
|---|---|---|---|
| `gateway-core` | domain + ports (~60 ports in `core/port`), JDK-only | none | yes (`aether-gateway-core`) |
| `gateway-router` | `ResilientRouter`, routing YAML, policy YAML, BYOK/stored credentials | core | yes |
| `gateway-providers` | `ProviderAdapter` impls: openai(-compatible + presets), anthropic, gemini, ollama, bedrock(+converse), vertex, azure-openai, `mock` (HTTP to mock-provider), `echo` | core | yes |
| `gateway-cache` | exact + semantic cache (pgvector/Redis/SQLite, ONNX embeddings) | core, sqlite | yes |
| `gateway-quota` | quotas, budgets, customer budgets (Redis+Lua / SQLite / in-memory) | core, sqlite | yes |
| `gateway-observability` | request log, metrics, GenAI telemetry, audit export | core, sqlite | yes |
| `gateway-sqlite` | Lite-mode SQLite (`LiteSchema`) | none | yes |
| `aether-spring-boot-starter` | in-process auto-config | core (api), router, providers, cache, quota, observability | yes |
| `gateway-registry` | prompt registry (Postgres/SQLite) | core, sqlite | no |
| `gateway-admin` | `/admin/**` control plane | core, router | no |
| `gateway-proxy` | deployable Boot app, HTTP/SSE, the request pipeline, Flyway | everything | no |
| `gateway-cli` | `aether` CLI (picocli-style command classes) | none (HTTP to admin API) | no |
| `gateway-bench` | load/eval harness (BENCHMARKS.md) | core | no |
| `mock-provider` | standalone OpenAI-shaped fake (`X-Mock-*` headers, `/_mock/config`) | none | no |
| `gateway-acceptance-tests` | Cucumber over HTTP (62 `.feature` files) | none (jars via Testcontainers) | no |

Outside Gradle: `console/` (React/Vite admin UI), `docs-site/` (Astro), `db/migrations`
(Flyway V1..V12, Postgres), `k8s/` (namespace, postgres, redis, mock-provider, gateway
deployment/PDB/HPA/NetworkPolicy/ServiceMonitor), `docker-compose.yml` and
`docker-compose.lite.yml`.

Boundary rules enforced by ArchUnit: `CoreHasNoFrameworkDependenciesTest`,
`ModuleDependencyDirectionTest` (in `gateway-core` tests, which pull other modules as
`testImplementation`), `LiteModeArchitectureTest`, `StarterArchitectureTest`
(starter must not depend on proxy/admin or Spring AI). A build check
(`build.gradle.kts`) fails if the starter reaches an unpublished module.

## 2. Public API surface

- **Maven Central** (`io.github.ashish-codejourney`, verified 2026-12-10): `aether-spring-boot-starter`
  (1.4.1, 1.5.0, 1.6.0) plus internal `aether-gateway-{core,router,providers,cache,quota,observability,sqlite}`.
  Docs state only the starter is a stable API. Source version is `0.0.0-SNAPSHOT` unless
  `-PreleaseVersion` or a `v*` tag sets it.
- **Starter 1.6.0 POM**: compile deps on the six internal modules, `spring-boot-autoconfigure`,
  `spring-web`, `spring-webflux`, resilience4j circuitbreaker + bulkhead. Its
  `<dependencyManagement>` also imports `spring-ai-bom`, `testcontainers-bom` and
  `spring-boot-dependencies` (harmless for consumers, but noisy; see risks).
- **Starter beans** (`AetherAutoConfiguration`, all `@ConditionalOnMissingBean`):
  `InstantSource`, `CircuitBreakerRegistry`, `BulkheadRegistry`, `RetryBackoff`,
  `ProviderCredentialStorePort` (in-memory), `ProviderCredentialVault`,
  `RoutingPolicyRepository`, `ResilientRouter`, `ChatCompletionUseCase`,
  `ChatStreamUseCase`, `EmbeddingUseCase`, `CachePort` (in-memory exact),
  `QuotaPort` (in-memory), `RequestLogPort`, `CostModelPort` (only with
  `aether.cost-model.location`).
- **Starter properties** (`AetherProperties`, record-based, defaults via `@DefaultValue`, not `@Validated`):
  `aether.routing.location` (default `classpath:routing.yaml`), `aether.cost-model.location`,
  `aether.cache.max-entries|max-bytes`, `aether.providers.anthropic.default-max-tokens|auto-cache-system-min-chars`,
  `aether.credentials.master-key|master-key-id|retired-master-keys|cache-ttl`.
- **HTTP (gateway-proxy)**: `/v1/chat/completions`, `/v1/responses`, `/v1/messages`
  (+ `count_tokens`, `batches`), `/v1/embeddings`, `/v1/models`, `/v1/batches`, `/v1/files`,
  `/mcp`, `/healthz`, `/.well-known/aether-receipt-keys`.
- **HTTP (gateway-admin)**: `/admin/{api-keys,keys,budget/forecast,cache,cost-model,costs,evaluations,experiments(+shadow),mcp,policies,prompts,provider-credentials,providers(+health, breaker),requests,routes,usage}`.
- **CLI** `aether`: keys, routes, costs, credentials, eval, receipts, setup, tail, Claude Code / Codex config.
- **Supported versions**: Java 25 only (toolchain; no lower `--release`), Spring Boot 4.1.x,
  Spring AI 2.0.0 (embeddings only, ADR-007).
  Note, 2026-12-26: since ADR-033 (increment 1.2) the published libraries target Java 21; the server stays on Java 25.

## 3. Test infrastructure and baseline

Three layers (ADR-009): JUnit 5 + AssertJ unit tests, Testcontainers `integrationTest`
source sets (cache, quota, registry, observability, router, bench), Cucumber acceptance
tests that run the proxy and mock-provider boot jars. JaCoCo on every module.

Test files: core 81, proxy 76, providers 45, observability 43 (+12 IT), quota 43 (+17 IT),
acceptance 38 (+62 features), admin 20, router 18 (+1 IT), cli 16, registry 12 (+4 IT),
mock-provider 10, bench 7 (+6 IT), starter 6, cache 4 (+3 IT), sqlite 2.

Baseline (this machine, 2026-12-10):

| Command | Result | Wall time | Tests (from JUnit XML) |
|---|---|---|---|
| `./gradlew build -x :gateway-bench:integrationTest -x :gateway-cache:integrationTest` | BUILD SUCCESSFUL, 91 tasks | 5m22s | unit 3176 (0 failed, 15 skipped); integrationTest 222 (0 failed) |
| `./gradlew :gateway-acceptance-tests:acceptanceTestLite` | BUILD SUCCESSFUL | 32s (jars already built) | 143 scenarios (0 failed, 10 skipped) |

The two excluded tasks need the ONNX embedding model download, which this machine cannot reach;
that is an environment limit, not a code failure. No pre-existing failures observed.

Published numbers (BENCHMARKS.md, not re-run): cache-hit end-to-end p95 8.9 ms; failover
from an injected outage p99 67.92 ms over 100 trials; semantic cache false-hit 28% at
0.94 with MiniLM-L6.

Existing test helpers that seed TestKit:
- `mock-provider` (separate app): `X-Mock-Fail` = 429/500/503/malformed/timeout, latency,
  fail rate, stream delay, truncate-at (partial streams), token counts, tool calls
  (`MockToolCalling`), deterministic embeddings, batches, `/_mock/config|reset|active-streams`.
- `gateway-providers` `EchoProviderAdapter` (in-process, deterministic) and `MockProviderAdapter` (HTTP).
- Starter `sample/SampleApplication` test with two stub providers and failover.
- No shared fake `ProviderAdapter`: router/proxy tests each hand-roll one.

## 4. Architectural constraints

- Hexagonal (ADR-001): core is JDK-only; all modules depend inward; proxy is the only aggregator.
- WebFlux for streaming, MVC + virtual threads elsewhere (ADR-002); `ChatStreamUseCase` uses `Flow.Publisher`.
- Resilience4j breakers/bulkheads (ADR-003), local breaker state with Redis advisory hint (ADR-004).
- Fail-open cache, fail-closed quota (ADR-005); reservation + reconciliation (ADR-006, 021, 025).
- Spring AI limited to embeddings (ADR-007): a `ChatModel` integration contradicts an accepted ADR
  and needs a superseding ADR.
  *Update 2026-12-27: [ADR-037](../adr/037-spring-ai-chat-model-on-aether-routing.md) supersedes
  ADR-007 in part; the optional `aether-spring-ai` module provides the `ChatModel`, and the gateway
  and the starter still do not use Spring AI for chat.*
- Preview Java features behind interfaces (ADR-008). Lite mode with SQLite (ADR-010).
- Starter keeps JDBC, Redis, Postgres, ONNX off the consumer classpath (Gradle excludes).

## 5. Feature status

| Feature | Status | Where |
|---|---|---|
| OpenAI / Responses / Anthropic Messages APIs, streaming | complete | `proxy/web/ChatCompletionController.java` (2194 lines), `web/responses`, `web/anthropic` |
| 11+ provider types incl. Azure OpenAI | complete | `gateway-providers/*` |
| Routing, retries, failover, breakers, bulkheads | complete | `router/resilience/ResilientRouter.java` |
| Exact + semantic + verified cache | complete in proxy; starter exact in-memory only, not applied automatically | `gateway-cache`, ADR-030/031 |
| Quotas, budgets, customer budgets, forecast, anomaly | complete in proxy; starter in-memory `QuotaPort` not applied | `gateway-quota`, ADR-021/024 |
| Prompt registry, evaluations, A/B, shadow | complete in proxy (registry unpublished) | `gateway-registry`, ADR-017/018/027 |
| PII (reversible), injection screening, canaries, policy rules, IP allowlist, BYOK, encrypted creds | complete in proxy; per-key canaries, tool-arg scanning not yet (`docs/guides/security.md`) | `core/domain/{pii,canary,policy,injection}` |
| MCP gateway | complete (first increment) | `proxy/web/mcp`, ADR-014, V12 |
| Metrics, GenAI telemetry (`gen_ai.client.*`), audit export S3/GCS/Azure/OTLP | complete in proxy | `gateway-observability`, ADR-013/029 |
| Trace propagation app → gateway → provider | partial: Micrometer tracing OTel bridge in proxy only; nothing in starter or provider adapters | `gateway-proxy/build.gradle.kts` |
| Signed receipts | complete | ADR-019 |
| Starter: routing/failover/creds in-process | complete | `aether-spring-boot-starter` |
| Starter: cache/quota/cost/log composition, Redis/Postgres adapters, Actuator health, property validation, metrics | documented as not done | `docs/spring-boot-starter.md` "What this first version does not do" |
| Spring AI `ChatModel` | intentionally absent (ADR-007). *Update 2026-12-27: provided by the optional `aether-spring-ai` module ([ADR-037](../adr/037-spring-ai-chat-model-on-aether-routing.md)); still absent from the starter itself* | `StarterArchitectureTest` |
| Business-operation attribution, per-app cost attribution | missing (per API key / customer only) | |
| App-level policy precedence, config-change audit | missing (policy YAML + per-key overrides only; per-key PII override config-only) | ADR-016 |
| Golden datasets, multi-model comparison, canary/rollback promotion | partial: eval runs, shadow, A/B exist; no promotion workflow | ADR-017/018/027 |
| Record/replay, JUnit extension, assertions | missing | |

## 6. Known bugs and limitations

- The request pipeline (PII, policy, quota, cache, canary, receipts, sessions) lives in the HTTP
  controller, so none of it is reachable in-process through the starter.
- Provider-type switch duplicated in `starter/ProviderAdapters.java` and `proxy/config/GatewayConfig.java`
  (drift risk; Azure had to be added twice). Neither is extensible: there is no SPI to register a
  custom provider type, which TestKit needs.
- `ResilientRouter` in the starter uses hard-coded `MAX_RETRIES_PER_PROVIDER` and attempt timeout; not configurable.
- `AetherProperties` has no `@Validated` constraints; bad values fail late.
- `ProviderAdapters` reads `System.getenv()` and `user.home` directly: a seam TestKit must bypass for hermetic tests.
- Local `integrationTest` for cache and bench need the ONNX model download (offline machines fail).
- Java 25-only toolchain limits adoption (most enterprise Java apps run 17/21); decided fix: Phase 1.2.

## 7. Compatibility risks

- Starter coordinates and bean names (`aether*`) are de facto API; keep `@ConditionalOnMissingBean` semantics.
- Internal artifacts are published; consumers may depend on them despite docs. Changing core
  records (`ChatCompletionRequest`, `ProviderResponse`) breaks them. Treat core ports as
  semi-public from Phase 2 on (TestKit exposes them).
- Flyway V1..V12 and `LiteSchema` must stay append-only; governance features need new migrations in both.
- `routing.yaml` schema is shared by proxy and starter; additions must be optional.
- TestKit must be `testImplementation`-only; the starter must never depend on it (add an ArchUnit + POM check).
- Starter POM `dependencyManagement` carries test BOMs; harmless today, cleaning it changes the POM.

## 8. Gap analysis per initiative

**TestKit (Phase 2).** Reuse: `ProviderAdapter` port, `ResilientRouter`, `RoutingSource`,
`EchoProviderAdapter`, mock-provider fault vocabulary (`MockFailure`, truncate-at, tool calls),
breaker/bulkhead registries, `QuotaPort` in-memory. Missing: provider-type SPI, an in-process
scriptable adapter, cassette store, matcher, redactor, JUnit extension, assertions, report.

**Spring Boot experience (Phase 1).** Reuse: starter. Missing: validated properties, configurable
retries/timeouts, Actuator health/info, Micrometer metrics in-process, provider SPI, composed use
case (cache + quota + cost), config metadata, optional Redis/JDBC auto-config, Spring AI module.

**Observability (Phase 3).** Reuse: GenAI telemetry, request log, cost model. Missing:
`@AetherOperation` attribution, app/operation tags with cardinality caps, `traceparent`
propagation in adapters and starter, cost by app/operation.

**Governance (Phase 4).** Reuse: policy rules (ADR-016), per-key overrides, audit export. Missing:
app identity, precedence model (global < app < key < request), tenant isolation tests,
config-change audit trail.

**Model migration (Phase 5).** Reuse: eval runs, judge port, shadow traffic, A/B assignment.
Missing: golden dataset format, comparison report, promotion state machine (dry-run, shadow,
canary %, rollback) on routes.

## 9. TestKit design (v1)

**Module layout.**
- `aether-testkit` (new, published): depends on `gateway-core` (api) and `gateway-router`; never on
  `gateway-proxy`, `gateway-admin`, Spring, or any network stack. JUnit 5 + AssertJ are `compileOnly`/
  optional-feature deps so plain-JUnit and Spring users both work.
- `aether-testkit-spring` (new, published, optional): `@AetherTest` slice that swaps the starter's
  adapters for TestKit ones, via a `@TestConfiguration` and the provider SPI.
- The provider SPI lives in `gateway-core` (done, ADR-034): `ProviderAdapterFactory { Optional<ProviderAdapter> create(ProviderDefinition p, ProviderAdapterContext c); }`,
  discovered as beans in both the starter and the proxy and asked before the built-in factory
  (`BuiltInProviderAdapters` in `gateway-providers`). It is in the core, not `gateway-router`, because
  `gateway-providers` may not depend on the router and the starter exposes only the core. TestKit registers type `aether-mock`.

**Mock provider (in-process).** `MockLlm implements ProviderAdapter`:
```java
MockLlm llm = MockLlm.named("primary")
    .when(request().model("gpt-4o").lastUserMessageContains("refund"))
        .thenReply("Refund approved").withUsage(12, 4)
    .when(request().hasTool("lookup_order")).thenToolCall("lookup_order", "{\"id\":42}")
    .when(anyRequest()).thenFail(Failure.rateLimited().retryAfter(Duration.ofSeconds(1)))
    .stream(Streaming.chunks(3).thenDrop());  // partial stream
```
Failures map to the same exceptions real adapters throw (status codes 429/500/503, timeouts,
malformed), so `ResilientRouter` failover and breakers behave as in production. Latency uses an
injectable `InstantSource`/virtual clock, not `sleep`, so tests stay fast and deterministic.
Circuit-open and budget-exhaustion scenarios are driven through the real registries and `QuotaPort`.

**Record/replay.** Off by default. Modes: `REPLAY` (default when a cassette exists; never calls
out, unmatched request fails), `RECORD` (explicit, e.g. `-Daether.testkit.mode=record`),
`RECORD_MISSING`. A recording adapter decorates the real `ProviderAdapter`.

**Cassette format v1** (`src/test/resources/aether-cassettes/<TestClass>/<method>.json`, one file per test):
```json
{ "format": "aether-cassette", "version": 1, "recordedWith": "aether-testkit 1.7.0",
  "interactions": [ { "id": 1, "provider": "openai", "operation": "chat",
    "request": { "model": "gpt-4o", "messages": [...], "tools": [...], "params": {"temperature": 0} },
    "response": { "status": 200, "body": {...} } | { "stream": [ {...}, {...} ], "terminal": "complete|dropped|error" },
    "latencyMs": 812 } ] }
```
Stored in the gateway's canonical `ChatCompletionRequest`/`ProviderResponse` shape, not
provider wire format, so cassettes survive provider-adapter changes. Readers reject unknown
major versions with a clear message.

**Matching rules.** Default key: provider + operation + model + canonical messages + tools +
sampling params (JSON canonicalised, keys sorted; reuse `ToolArgumentsCanonicalizer` logic).
Ignored by default: request ids, timestamps, `user`, stream options. Configurable
(`@AetherReplay(match = {MODEL, MESSAGES}, ignore = "params.temperature")`). Order: first unused
match, then sequential fallback. A miss throws `CassetteMismatchException` naming the closest
recorded interaction and a field-level diff (reuse CLI `LineDiff`).

**Redaction defaults** (applied before write, verified on read): drop `Authorization`,
`api-key`, `x-api-key`, `x-goog-api-key`, AWS SigV4 headers, cookies; mask values matching
key patterns (`sk-...`, `AKIA...`); PII masking via the existing `core/domain/pii` detectors
with stable placeholders so matching still works. Recording fails if a known secret value
(from the configured credentials) survives redaction.

**JUnit 5 extension.** `@AetherTest` / `@AetherReplay("cassette-name")` / `@AetherMock`
parameter injection, implemented as `BeforeEachCallback`, `AfterEachCallback`,
`ParameterResolver`. State is stored in `ExtensionContext.Store` per test method, never in statics;
each test gets its own `MockLlm`, router, breaker/bulkhead registries and clock, so
`junit.jupiter.execution.parallel` is safe. Cassette writes go to a temp file then atomic move.
Fluent assertions:
`assertThatAether(ctx).usedProvider("fallback").failedOverFrom("primary").madeNoExternalProviderCalls().totalTokensAtMost(500)`,
backed by a recording `ProviderAttemptObserver`.

**Report.** Per-run JSON + Markdown under `build/reports/aether-testkit/`: calls per test,
providers hit, cassette hits/misses, simulated failures, token and cost totals.

## 10. Phased plan

Phases: 0 audit (this) · 1 Spring Boot experience · 2 TestKit (then `aether-spring-ai`) ·
2P pipeline extraction · 3 observability · 4 governance · 5 model migration · 6 release readiness. Every PR: TDD, existing suites green,
no public API removals, `./gradlew build` and `acceptanceTestLite` pass.

### Phase 1 — Spring Boot experience

| # | PR | Module | API sketch | Compat / security | Tests |
|---|---|---|---|---|---|
| 1.1 | Provider adapter SPI; single built-in factory shared by starter and proxy (done, ADR-034) | core, providers, router, starter, proxy | `ProviderAdapterFactory` port, `ProviderDefinition`, `ProviderAdapterContext` in `gateway-core`; `BuiltInProviderAdapters` in `gateway-providers`; `ProviderAdapterResolver` in `gateway-router` | removes duplicated switch; same types and names; an unrecognised type is now refused at load instead of becoming `mock` | parity test: every type in old switches resolves identically; proxy + starter tests |
| 1.2 | Java 21 bytecode for client libraries | build (starter, core, router, providers, cache, quota, observability, sqlite; later testkit, spring-ai) | `options.release = 21` for published modules; server modules stay on 25 | consumers on Java 21+; any Java 22+ API or preview use in published modules must move behind the server side or be replaced (ADR-008) | CI task reads every published jar and fails unless all classes are major version 65; starter sample test on a JDK 21 toolchain |
| 1.3 | Validated starter properties + config metadata | starter | `@Validated` on `AetherProperties`; `spring-boot-configuration-processor` | new failures only for already-invalid values; master key stays out of `toString` | context-runner tests for each invalid value |
| 1.4 | Configurable resilience | starter | `aether.resilience.max-retries-per-provider`, `attempt-timeout` (defaults = current constants) | defaults unchanged | context-runner + failover sample |
| 1.5 | Actuator health/info | starter | `AetherHealthIndicator` (breaker states, route load) `@ConditionalOnClass(HealthIndicator)` | Actuator stays optional; no secrets in details | context runner with/without actuator |
| 1.6 | In-process metrics | starter, observability | Micrometer `gen_ai.client.*` via `ProviderAttemptObserver` when `MeterRegistry` present | bounded tags (provider, model, outcome) | `SimpleMeterRegistry` assertions |
| 1.7 | Composed use case (cache + quota + cost around the router) | router, starter | `AetherClient` facade: `chat(...)`, `stream(...)`, opt-in per property | off by default to keep starter 1.6.0 behaviour; stages added in Phase 2P | unit + sample app |
| 1.8 | Optional Redis/JDBC adapters | starter | `@ConditionalOnBean(RedisConnectionFactory)` etc. | must keep excludes; ADR on starter persistence | Testcontainers IT |

### Phase 2 — TestKit

| # | PR | Module | API sketch | Compat / security | Tests |
|---|---|---|---|---|---|
| 2.1 | ADR + module skeleton, ArchUnit rule "starter/proxy never depend on testkit", POM check | `aether-testkit` | package `com.aether.gateway.testkit` (root to confirm in the ADR); core ports declared stable API in the same ADR | published only after 2.5; `--release 21` | ArchUnit, build check |
| 2.2 | `MockLlm` scripted adapter: replies, usage, tool calls | testkit | `MockLlm`, `RequestMatchers`, `Reply` | none | unit through `ProviderAdapter` |
| 2.3 | Failure + latency + streaming simulation (429/500/503/timeout/malformed/partial stream) with virtual clock | testkit | `Failure.*`, `Streaming.*` | reuse `MockFailure` vocabulary | `ResilientRouter` failover/breaker tests using `MockLlm` |
| 2.4 | In-process harness: router + registries + quota from `routing.yaml` | testkit | `AetherHarness.fromRouting("routing.yaml").provider("primary", llm)` | via 1.1 SPI | circuit-open, budget-exhausted scenarios |
| 2.5 | JUnit 5 extension + assertions | testkit | `@AetherTest`, `@AetherMock`, `assertThatAether()` | `compileOnly` JUnit | parallel execution test (`junit.jupiter.execution.parallel.enabled`) |
| 2.6 | Cassette v1 model, reader/writer, versioning | testkit | `Cassette`, `CassetteStore` | format doc; reject unknown majors | golden-file tests |
| 2.7 | Matcher + mismatch diagnostics | testkit | `MatchRule`, `CassetteMismatchException` | — | table-driven matching tests |
| 2.8 | Redaction (headers, key patterns, PII) + secret-leak guard | testkit | `Redactor`, `@AetherReplay(redact=...)` | fail recording on leaks | unit with seeded secrets |
| 2.9 | Record/replay modes + `@AetherReplay` | testkit | `mode = REPLAY|RECORD|RECORD_MISSING`, system property override | default never calls network | replay test without network (assert no sockets) |
| 2.10 | Spring integration slice (*built as `@AetherSpringTest` and `@SpringAiCassettes`, [ADR-044](../adr/044-testkit-in-spring-tests.md)*) | `aether-testkit-spring` | swaps starter adapters | test scope only | sample app test |
| 2.11 | Test report (JSON + Markdown) | testkit | `TestExecutionListener` | — | report snapshot test |
| 2.12 | Docs, sample project, publish | docs, build | add to `publishedModules` | version in lockstep with the starter | docs build |
| 2.13 | ADR superseding ADR-007 (Spring AI chat scope) | docs/adr | decision record; `StarterArchitectureTest` keeps the starter Spring-AI-free | ADR-007 marked superseded | — |
| 2.14 | `aether-spring-ai` optional artifact | new `aether-spring-ai` | `AetherChatModel implements ChatModel` (+ streaming), auto-config when Spring AI present | separate artifact, `--release 21`; document fields Spring AI cannot carry | contract tests driven by TestKit `MockLlm` |

TestKit v1 is in-process only: no mode against a running gateway (HTTP/mock-provider) in v1.

### Phase 2P — request-pipeline extraction

Goal: move pipeline stages out of `ChatCompletionController` into reusable domain services
(core ports + router/module implementations) so the starter and `AetherClient` can compose them.
Rules for every PR: one stage per PR; characterisation tests pinned through the proxy HTTP
surface (and acceptance suite) before the move; proxy behaviour and responses unchanged;
no new public starter wiring until the stage is extracted.

| # | PR | Module | API sketch | Notes | Tests |
|---|---|---|---|---|---|
| P.0 | Characterisation suite for the chat pipeline order and error envelopes | proxy tests | — | locks current behaviour (incl. streaming) | MockMvc/WebTestClient + `acceptanceTestLite` |
| P.1 | Pipeline stage contract | core | `PipelineStage` / `RequestContext` (immutable) | no behaviour change | unit |
| P.2 | Request admission + payload limits | core/router | `AdmissionStage` | | characterisation green |
| P.3 | Policies (ADR-016) | router | `PolicyStage` | | characterisation green |
| P.4 | PII redaction/restoration (ADR-012) | core/router | `PiiStage` | reversible mapping stays request-scoped | characterisation green |
| P.5 | Injection screening + canaries | router | `ScreeningStage` | | characterisation green |
| P.6 | Quota/budget reservation + settlement (ADR-006/021) | router + quota | `QuotaStage` | fail-closed preserved (ADR-005) | characterisation + quota ITs |
| P.7 | Cache lookup/store (ADR-030/031) | router + cache | `CacheStage` | fail-open preserved | characterisation + cache tests |
| P.8 | Receipts (ADR-019) and request log | router + observability | `ReceiptStage` | | characterisation green |
| P.9 | Starter composition | starter | `AetherClient` gains opt-in stages | off by default | context-runner + TestKit scenarios |

Phase 2P runs after TestKit core (2.1-2.9), which gives the extracted stages a fast in-process
test harness, and must finish before Phase 4 (governance builds on the policy stage).

Phases 3-6 to be broken down after Phase 2 lands; their scope is in section 8.

## 11. Decisions (2026-12-10)

Decided by the owner; the plan above reflects them.

1. **TestKit scope**: v1 is in-process only. No remote-gateway mode in v1.
2. **Java baseline**: client libraries (starter, `aether-testkit`, `aether-testkit-spring`,
   `aether-spring-ai` and the published modules they depend on) compile with `--release 21`; the
   gateway server stays on Java 25. Increment 1.2, with a CI check that published jars are
   class-file version 65.
3. **Spring AI**: a new ADR supersedes ADR-007; a separate optional `aether-spring-ai`
   artifact ships after TestKit core (2.13, 2.14). The starter stays Spring-AI-free.
4. **Pipeline**: request-pipeline stages are extracted from `ChatCompletionController` into
   reusable domain services, one stage per PR, behind characterisation tests, proxy behaviour
   unchanged (Phase 2P, before Phase 4).
5. **Artifacts**: `aether-testkit` and `aether-testkit-spring`.
6. **Cassettes**: JSON, one file per test.
7. **Versioning**: TestKit versions move in lockstep with the starter.
8. **Stable API**: core ports (`ProviderAdapter`, request/response records) are declared a
   stable API once TestKit depends on them (recorded in the 2.1 ADR).
