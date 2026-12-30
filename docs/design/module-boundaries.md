---
title: "Module boundaries"
---

Gradle multi-module layout and dependency direction, per ADR-001. This is
what the ArchUnit rules in the build encode mechanically.

```
aether-gateway/
├── gateway-core/           domain model, ports/interfaces. Depends on: nothing but the JDK.
├── gateway-router/         orchestration: implements driving ports via driven ports. Depends on: gateway-core.
├── gateway-proxy/          HTTP/SSE driving adapter + the deployable Spring Boot app. Depends on: gateway-core, gateway-router, gateway-providers, gateway-quota, gateway-cache, gateway-registry, gateway-observability, gateway-admin.
├── gateway-providers/      driven adapter: ProviderAdapter implementations (mock, later ollama/groq/gemini). Depends on: gateway-core.
├── gateway-cache/          driven adapter: CachePort against pgvector + Redis. Depends on: gateway-core.
├── gateway-quota/          driven adapter: QuotaPort against Redis + Lua. Depends on: gateway-core.
├── gateway-registry/       driven adapter: PromptRegistryPort against Postgres. Depends on: gateway-core.
├── gateway-observability/  driven adapter: RequestLogPort, metrics port. Depends on: gateway-core.
├── gateway-admin/          HTTP driving adapter, control plane. Depends on: gateway-core, gateway-router.
├── gateway-bench/          driving adapter: load generator, eval harness (see BENCHMARKS.md). Depends on: gateway-core (request/response shapes only, for building realistic load).
├── aether-spring-boot-starter/  auto-configuration for embedding the gateway in-process. Depends on: gateway-core, gateway-router, gateway-providers, gateway-cache, gateway-quota, gateway-observability. MUST NOT depend on gateway-proxy or gateway-admin (StarterArchitectureTest).
├── aether-testkit/         published test library: scripted mock providers and the router in-process (ADR-035). Depends on: gateway-core, gateway-router. No other module may depend on it outside its test scope (root build check), and it MUST NOT use Spring, Reactor or a network client (TestKitArchitectureTest).
├── aether-testkit-spring/  published test library: the TestKit in Spring Boot tests (ADR-044). Depends on: aether-testkit, gateway-router; aether-spring-boot-starter and Spring AI at compile time only, each used by its own half (TestKitSpringArchitectureTest). Test scope only, like aether-testkit.
├── mock-provider/          standalone Spring Boot app, NOT part of the hexagon. Depends on: nothing internal.
├── gateway-acceptance-tests/  Cucumber-JVM suite, driving adapter. Depends on: an HTTP test client only. MUST NOT depend on gateway-core or any other internal module.
└── gateway-live-tests/     test-only, never published: the live provider verification suite. Depends on: gateway-core, gateway-providers (test scope); starts mock-provider's boot jar for its dry run.
```

## Dependency direction rule

`gateway-core` depends on nothing but the JDK (plus JUnit 5/AssertJ as
test-only dependencies). Every other module depends inward, toward
`gateway-core`, directly or transitively. No module `gateway-core`
depends on may exist; ArchUnit fails the build if this is violated.

`gateway-proxy` is the one module allowed to depend on every other
gateway-* module, because it hosts the deployable Spring Boot application
(`@SpringBootApplication` main class) that assembles the whole system at
runtime via component scanning and dependency injection. This is a
one-directional aggregation dependency for wiring purposes only;
`gateway-router`, `gateway-providers`, etc. never depend back on
`gateway-proxy`.

`gateway-admin` depends on `gateway-core` and `gateway-router` (to call
the same driving ports `gateway-proxy` calls, for endpoints like
`POST /admin/routes/reload` and `GET /admin/providers/{name}/breaker`),
but not on `gateway-proxy`.

`mock-provider` is architecturally external to the gateway; it is built
as a separate Spring Boot application in the same Gradle build for
convenience (one `docker compose up` brings both up), but shares no
gateway-* module dependency. `gateway-providers`' `MockProviderAdapter`
talks to it exclusively over HTTP, the same way it will later talk to a
real provider.

`gateway-live-tests` has no main source set. Its tests call the real
provider adapters in `gateway-providers` directly, the way
`gateway-router` does through the `ProviderAdapter` port, against the
providers' real APIs (`liveTest`, never part of `build`) or against
`mock-provider` started as a separate process (the dry run in `test`).
See [Live verification](../guides/live-verification.md).

`gateway-acceptance-tests` depends only on an HTTP test client and
Cucumber/JUnit test infrastructure. It drives the running system
(started via Testcontainers or against the Compose stack) purely through
its public HTTP/SSE surface and must never import a class from
`gateway-core` or any other internal module; doing so would let a
behavioral test assert on internals instead of client-observable
behavior, defeating its purpose as a driving adapter.

## Provider adapter factory (ADR-034)

Which adapter a routing.yaml provider `type` gets is decided in one place,
behind a port, so `gateway-proxy` and `aether-spring-boot-starter` cannot
drift apart:

- `gateway-core` holds the port, `ProviderAdapterFactory`, and the types
  it speaks: `ProviderDefinition` (what routing.yaml says about one
  provider), `ProviderAdapterContext` (environment, home directory, clock,
  endpoint check, resolved API key) and `BuiltInProviderTypes`. They are in
  the core because `gateway-providers` may depend on nothing else, and
  because the starter exposes only `gateway-core` to applications.
- `gateway-providers` holds the built-in implementation,
  `BuiltInProviderAdapters`. It still does not depend on `gateway-router`:
  it reads a provider through the `ProviderDefinition` interface.
- `gateway-router` holds `ProviderAdapterResolver`, which resolves the
  provider's API key and asks the factories in order. Its routing records
  (`ProviderConfig`, `CloudSettings`, `AzureSettings`) implement
  `ProviderDefinition`. It still depends only on `gateway-core`.
- `gateway-proxy` and the starter each construct the resolver with the
  `ProviderAdapterFactory` beans they find plus the built-in factory. This
  is the only wiring left in them.

No module gained a dependency on another module.

## Verification

Every item in this list was checked line by line against the original
design's module list when the layout was first set up: `gateway-core`,
`gateway-proxy`, `gateway-router`, `gateway-providers`, `gateway-cache`,
`gateway-quota`, `gateway-registry`, `gateway-observability`,
`gateway-admin`, `gateway-bench`, `mock-provider` all present.
`gateway-acceptance-tests` is an addition beyond that original list,
justified by ADR-009 as the home for the
Cucumber-JVM behavioral test suite; it introduces no production
dependency and does not change the hexagon itself.
