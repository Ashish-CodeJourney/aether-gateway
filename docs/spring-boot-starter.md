---
title: Spring Boot starter
sidebar:
  order: 5
---

`aether-spring-boot-starter` runs the gateway's routing, failover, circuit breakers, bulkheads and retries inside your own Spring Boot application, with no separate gateway process and no HTTP hop. It has no dependency on `gateway-proxy` or `gateway-admin`, so it adds no web endpoints to your application.

[Beta](guides/feature-status.md#beta) · Routing, failover and resilience are tested in-process against stub providers; [what it does not do yet](#what-this-first-version-does-not-do) is listed below.

## Adding the starter

The starter is published to Maven Central from release 1.4.1 onwards, under the group `io.github.ashish-codejourney`. It needs Spring Boot 4.1 and Java 21 or newer.

| | Java |
|---|---|
| The starter and the modules it brings in from Maven Central | 21 or newer |
| The gateway server (jars, Docker images, the `aether` CLI) | 25 |

Releases up to 1.6.0 were compiled for Java 25 only, so on Java 21 use a later release. Every class in the published jars is checked to be Java 21 bytecode, and the starter's tests run on a Java 21 runtime in CI ([ADR-033](adr/033-java-21-baseline-for-published-libraries.md)).

Gradle (Kotlin DSL):

```kotlin
dependencies {
    implementation("io.github.ashish-codejourney:aether-spring-boot-starter:1.6.0")
}
```

Maven:

```xml
<dependency>
    <groupId>io.github.ashish-codejourney</groupId>
    <artifactId>aether-spring-boot-starter</artifactId>
    <version>1.6.0</version>
</dependency>
```

Use the latest version listed on [Maven Central](https://central.sonatype.com/artifact/io.github.ashish-codejourney/aether-spring-boot-starter).

A few things to know:

- **The starter's API may still change within 1.x.** Configuration properties and bean types can change in a minor release; the release notes say when they do.
- **Only depend on the starter.** It pulls in `aether-gateway-core`, `aether-gateway-router`, `aether-gateway-providers`, `aether-gateway-cache`, `aether-gateway-quota`, `aether-gateway-observability` and `aether-gateway-sqlite` from the same group. Those are internal modules, published only because the starter needs them, and are not a stable API, with one exception: the port interfaces and domain types in `aether-gateway-core` that the [TestKit](guides/testkit.md) exposes are held stable ([ADR-035](adr/035-testkit-in-process-testing-library.md)).
- **Local builds.** To try unreleased changes, run `./gradlew publishToMavenLocal` in `aether-gateway/` (it publishes version `0.0.0-SNAPSHOT`, or pass `-PreleaseVersion=<version>`) and add `mavenLocal()` to your repositories.

## Configuration

Put a `routing.yaml` on the classpath (the same format as the gateway's, see [Routing policy](/docs/design/routing-policy/)) or point at one:

```yaml
aether:
  routing:
    location: classpath:routing.yaml   # default; any Spring resource location, e.g. file:/etc/aether/routing.yaml
  cost-model:
    location: classpath:cost-model.yaml   # optional; no CostModelPort bean without it
  cache:
    max-entries: 10000
    max-bytes: 67108864
  providers:
    anthropic:
      default-max-tokens: 4096
      auto-cache-system-min-chars: 0
  security:
    allowed-provider-hosts: []   # e.g. [localhost, 10.20.0.0/16] for a local Ollama or vLLM
```

A provider `baseUrl` that resolves to a loopback or private address fails the context at startup unless its host is in `aether.security.allowed-provider-hosts`; see [self-hosted models](/docs/guides/providers/#self-hosted-models-ollama-vllm-and-others).

Provider credentials are read from the environment variables named by each provider's `apiKeyEnvVar`, exactly as in the gateway.

A provider can instead name a stored, encrypted credential with `credentialsRef` (see [stored provider credentials](/docs/guides/security/#stored-provider-credentials)). Set a master key and store the secret through the `ProviderCredentialVault` bean; the key is read on each call, so `vault.rotate(...)` applies to the next request:

```yaml
aether:
  credentials:
    master-key: ${AETHER_CREDENTIALS_MASTER_KEY}   # Base64 of 32 bytes; unset disables credentialsRef
    master-key-id: primary                          # default
    retired-master-keys: ""                         # id:base64,... kept only to decrypt during a master-key rotation
    cache-ttl: PT30S                                # how long a revealed secret is kept in memory
```

```java
vault.create("team-a-openai", secretFromYourSecretManager);
```

The starter keeps the ciphertext in memory by default; define your own `ProviderCredentialStorePort` bean to persist it. There is no admin HTTP API, per-key "bring your own key" mapping or file/KMS master-key source in the starter: those live in the gateway's HTTP and admin layers.

### Supported provider types

The starter builds the same adapters as the gateway for every provider `type` in `routing.yaml`:

| `type` | Adapter | Credentials |
| --- | --- | --- |
| `openai`, `openai-compatible`, `groq` | OpenAI-compatible Chat Completions | `apiKeyEnvVar` |
| `anthropic` | Anthropic Messages | `apiKeyEnvVar` |
| `gemini` | Gemini API | `apiKeyEnvVar` |
| `ollama` | Ollama | `apiKeyEnvVar` (optional) |
| `bedrock` | Claude on Bedrock (InvokeModel) | `credentials: static` (the `aws*EnvVar` settings) or `credentials: default` (AWS default chain) |
| `bedrock-converse` | Any Bedrock model through the Converse API | `credentials: static` or `credentials: default` |
| `vertex` | Vertex AI; `publisher: anthropic` (default) for Claude, `publisher: google` for Gemini | `credentials: static` (`serviceAccountEnvVar`) or `credentials: default` (Google Application Default Credentials) |
| `echo` | in-process echo, for tests | none |

Any other type falls back to the mock adapter. See [Routing policy](/docs/design/routing-policy/) for each type's settings.

## Beans

| Bean | Default implementation |
| --- | --- |
| `ChatCompletionUseCase`, `ChatStreamUseCase` | `ResilientRouter`: walks the route's chain with per-provider circuit breakers, bulkheads and retries |
| `EmbeddingUseCase` | `ResilientEmbeddingRouter`, sharing the same breakers and bulkheads |
| `CachePort` | in-memory exact-match cache (bounded by `aether.cache.*`) |
| `QuotaPort` | in-memory quota adapter |
| `RequestLogPort` | in-memory request log (last 10,000 entries) |
| `CostModelPort` | `CostModelRepository`, only when `aether.cost-model.location` is set |
| `ProviderCredentialStorePort`, `ProviderCredentialVault` | in-memory encrypted credential store and the vault `credentialsRef` providers read from, sealed with `aether.credentials.master-key` |
| `CircuitBreakerRegistry`, `BulkheadRegistry`, `RetryBackoff`, `RoutingPolicyRepository` | the same defaults as the gateway |

Every bean is `@ConditionalOnMissingBean`: define your own to replace it.

```java
@Service
record Assistant(ChatCompletionUseCase chat) {
    String ask(String question) {
        var response = chat.complete(new ChatCompletionRequest("smart", List.of(new ChatMessage("user", question)), false));
        return switch (response) {
            case ProviderResponse.Completion c -> c.response().choices().getFirst().message().content();
            case ProviderResponse.ProviderError e -> throw new IllegalStateException(e.message());
            case ProviderResponse.StreamChunk s -> throw new IllegalStateException("unexpected chunk");
        };
    }
}
```

A runnable sample, `SampleApplication`, lives in the starter's tests (`aether-spring-boot-starter/src/test/java/com/aether/gateway/starter/sample`). Its test starts two stub providers, takes the first one down, and checks that the answer comes from the second, configured only through `application.yml` and `routing.yaml`.

## What this first version does not do

- **Cache and cost are not applied automatically.** The cache, quota, request log and cost model are available as beans, but the use cases do not consult them on their own: in the gateway that composition happens in the HTTP layer, which the starter leaves out. Call `CachePort` and `CostModelPort` around your own calls for now; a composed use case is a follow-up.
- **No Redis or Postgres adapters.** The starter keeps JDBC, Redis, Postgres and the ONNX embedding model off your classpath and wires in-memory adapters only. Shared breaker hints, durable quotas and the semantic cache are a follow-up, to be auto-configured with `@ConditionalOnClass` / `@ConditionalOnBean` when the application already has those connections.
- **No Spring AI `ChatModel`.** [ADR-007](/docs/adr/spring-ai-scope-embeddings-only/) limits Spring AI to in-process embeddings because its chat abstraction normalises requests and drops fields the gateway must pass through. Wrapping the gateway in a `ChatModel` would reintroduce that loss, so the starter does not provide one; an ArchUnit test keeps Spring AI out of the starter.
- **No Maven Central publishing.** Signing and Central publishing are a follow-up.
- **No hot reload endpoint.** `RoutingPolicyRepository.reload()` can be called from your own code; there is no admin API.
- **Provider adapter wiring is duplicated** between the starter and `gateway-proxy`'s `GatewayConfig`; moving it into one shared place is a follow-up.
