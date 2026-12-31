---
title: Spring Boot starter
description: "aether-spring-boot-starter runs the gateway's routing, failover, circuit breakers, bulkheads and retries inside your own Spring Boot application, with no separate gateway process."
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

Releases up to 1.6.0 were compiled for Java 25 only, so on Java 21 use 1.7.0 or later. Every class in the published jars is checked to be Java 21 bytecode, and the starter's tests run on a Java 21 runtime in CI ([ADR-033](adr/033-java-21-baseline-for-published-libraries.md)).

Gradle (Kotlin DSL):

```kotlin
dependencies {
    implementation("io.github.ashish-codejourney:aether-spring-boot-starter:1.7.0")
}
```

Maven:

```xml
<dependency>
    <groupId>io.github.ashish-codejourney</groupId>
    <artifactId>aether-spring-boot-starter</artifactId>
    <version>1.7.0</version>
</dependency>
```

Use the latest version listed on [Maven Central](https://central.sonatype.com/artifact/io.github.ashish-codejourney/aether-spring-boot-starter).

A few things to know:

- **The starter's API may still change within 1.x.** Configuration properties and bean types can change in a minor release; the release notes say when they do.
- **Only depend on the starter.** It pulls in `aether-gateway-core`, `aether-gateway-router`, `aether-gateway-providers`, `aether-gateway-cache`, `aether-gateway-quota`, `aether-gateway-observability` and `aether-gateway-sqlite` from the same group. Those are internal modules, published only because the starter needs them, and are not a stable API, with one exception: the port interfaces and domain types in `aether-gateway-core` that the [TestKit](guides/testkit.md) exposes are held stable ([ADR-035](adr/035-testkit-in-process-testing-library.md)).
- **Local builds.** To try unreleased changes, run `./gradlew publishToMavenLocal` in `aether-gateway/` (it publishes version `0.0.0-SNAPSHOT`, or pass `-PreleaseVersion=<version>`) and add `mavenLocal()` to your repositories.

## What it adds to your classpath

The starter brings Aether's own modules and the library families below, and nothing else. A test in the build compares this list with the starter's runtime classpath and fails when a library from any other family appears.

| Library | What it is there for |
| --- | --- |
| Aether's own modules | `aether-gateway-core`, `-router`, `-providers`, `-cache`, `-quota`, `-observability` and `-sqlite`. The last one is a few kilobytes of schema code for the gateway's SQLite stores and brings no driver |
| Spring Framework and Spring Boot | `spring-web` and `spring-webflux` for the HTTP clients that call the providers, and `spring-boot-autoconfigure`. `spring-webflux` on the classpath does not make a Spring MVC application reactive: Spring Boot still picks the servlet stack when Spring MVC is present |
| Reactor | `reactor-core`, for streamed responses |
| Resilience4j | circuit breakers and bulkheads |
| Micrometer | the metrics, observation and tracing APIs; no registry and no exporter |
| Jackson and SnakeYAML | provider JSON, `routing.yaml` and price files |
| SLF4J and JSpecify | the logging facade and nullness annotations |

**No JDBC driver, no connection pool and no database or Redis client.** The cache, the quota store, the request log and the credential store the starter wires are all in memory. The internal modules also hold the gateway's SQLite, Postgres and Redis stores; the starter excludes what those need (`sqlite-jdbc`, the Postgres driver, Spring's JDBC and Redis starters, the ONNX embedding model) and does not wire them.

**Upgrading from 1.6.0 or earlier.** Those releases put `org.xerial:sqlite-jdbc`, 12 MB with native libraries for every platform, on the runtime classpath by mistake; nothing in the starter used it. If your application relied on it being there, for a SQLite database of its own or because it builds one of the internal SQLite stores by hand, declare it yourself. Spring Boot manages the version:

```kotlin
runtimeOnly("org.xerial:sqlite-jdbc")
```

```xml
<dependency>
    <groupId>org.xerial</groupId>
    <artifactId>sqlite-jdbc</artifactId>
    <scope>runtime</scope>
</dependency>
```

## Configuration

Put a `routing.yaml` on the classpath (the same format as the gateway's, see [Routing policy](/docs/design/routing-policy/)) or point at one:

```yaml
aether:
  routing:
    location: classpath:routing.yaml   # default; any Spring resource location, e.g. file:/etc/aether/routing.yaml
    fail-on-missing-credentials: false # true: do not start when a provider's key variable is unset
    timeouts:                          # limits on calls to providers; these are the defaults
      connect: 5s
      response: 5m                     # a call that is not streamed
      first-chunk: 5m                  # a stream's first chunk
      stream-idle: 2m                  # silence between two chunks
      request: 10m                     # one request across retries and failovers
      batch-transfer: 30m              # a call of a batch, in place of response
    retries:                           # these and the next two are the defaults; see "Resilience and timeouts"
      per-provider: 1                  # times a failed provider is asked again
      backoff-base: 30ms               # random wait of up to this, doubled for each retry
      backoff-max: 2s
    circuit-breaker:                   # one per provider and model
      window: 5                        # latest calls the failure rate is taken over
      minimum-calls: 3
      failure-rate: 50                 # percent
      open-time: 5s
      half-open-calls: 2
    bulkhead:                          # one per provider
      max-concurrent-calls: 50
    retry-after:
      max-wait: 10s                    # longest Retry-After honoured; 0s turns waiting off
  cost-model:
    location: classpath:my-prices.yaml   # optional; your own prices, asked before the built-in list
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

A call that reaches one of the `timeouts` is cut, recorded as `504 provider_timeout` and failed over to the next provider; a provider or a route can set its own in `routing.yaml`. See [Timeouts](/docs/guides/routing/#timeouts). Up to 1.6.0 the starter had no such limits and a provider that never answered held the calling thread.

A provider that says [how long to wait](/docs/guides/routing/#when-a-provider-says-how-long-to-wait) does not hold a call up while the route has another provider. Without one, it is asked again after that wait, if it is at most `retry-after.max-wait`. The `ProviderError` of a call nobody could serve has the wait in `retryAfter()`.

A provider `baseUrl` that resolves to a loopback or private address fails the context at startup unless its host is in `aether.security.allowed-provider-hosts`; see [self-hosted models](/docs/guides/providers/#self-hosted-models-ollama-vllm-and-others). A host that does not resolve at all does not: the application starts, logs a `WARN`, and does not call that provider until its host resolves and its addresses pass the same check, so a test or a restart needs no DNS. See [when a provider host does not resolve](/docs/guides/providers/#when-a-provider-host-does-not-resolve).

A provider whose key variable is not set does not stop the application. At startup it logs one `WARN` per such provider, naming the provider and the variable (logger `com.aether.gateway.router.routing.RoutingPolicyRepository`), and at request time that provider is passed over: the next one in the chain is tried, and if there is none the call returns `401 provider_credentials_missing`. Set `aether.routing.fail-on-missing-credentials=true` to fail the context instead, which is the safer choice in production. `RoutingPolicyRepository.providerProblems()` lists the providers concerned at any time. See [missing credentials](/docs/guides/providers/#missing-credentials) for what is checked per provider type.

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
import com.aether.gateway.core.domain.credentials.ProviderCredentialVault;
import org.springframework.stereotype.Service;

@Service
record TeamCredentials(ProviderCredentialVault vault) {

    void store(String secretFromYourSecretManager) {
        vault.create("team-a-openai", secretFromYourSecretManager);
    }
}
```

The starter keeps the ciphertext in memory by default; define your own `ProviderCredentialStorePort` bean to persist it. There is no admin HTTP API, per-key "bring your own key" mapping or file/KMS master-key source in the starter: those live in the gateway's HTTP and admin layers.

### Resilience and timeouts

The starter has the gateway's timeouts, retries, circuit breakers and bulkheads, under the same property names, with the same defaults and the same checks: a value that cannot be used stops the application from starting and the message names the property. What each one does is in the routing guide ([retries, circuit breakers and bulkheads](/docs/guides/routing/#retries-circuit-breakers-and-bulkheads), [timeouts](/docs/guides/routing/#timeouts)); the ranges are in the [configuration reference](/docs/configuration/#retries-circuit-breakers-and-bulkheads). Up to 1.6.0 all of them were fixed.

The defaults suit many short calls. **An application whose answers take minutes** should change most of them. This one asks for reports that take up to twenty minutes, not streamed, ten a minute, from a chain of two providers:

```yaml
aether:
  routing:
    timeouts:
      response: 20m                # the longest good answer; the default would cut it at 5m
      request: 45m                 # both providers' turns: 20m + 20m, and some room
    retries:
      per-provider: 0              # a call may fail after many minutes; go to the next provider at once
    circuit-breaker:
      window: 10                   # judge a provider on more calls, as each one is expensive to lose
      minimum-calls: 5
      open-time: 1m                # a provider in trouble rarely recovers within 5s
    bulkhead:
      max-concurrent-calls: 200    # 10 calls a minute x 20 minutes each
```

- **Raise `request` with `response`.** `request` covers the whole chain. Left at ten minutes it would cut the first attempt at ten, and leave the fallback no time.
- **Size the bulkhead for the time a call takes.** Calls beyond it are not queued: they go to the next provider, or fail when there is none.
- **A blocking call holds its thread for as long as it runs.** Use virtual threads (`spring.threads.virtual.enabled=true`), and check the timeouts in front of your application: a load balancer often gives up after a minute.
- **Streaming is the better fit** where a person is waiting. Then `first-chunk` and `stream-idle` are the limits that matter, not `response`, and `request` stops counting at the first chunk.
- **Fast routes in the same application** can set shorter `timeouts` of their own in `routing.yaml`. Retries, breaker and bulkhead settings hold for all providers.

An application's own `CircuitBreakerRegistry`, `BulkheadRegistry` or `RetryBackoff` bean replaces the starter's, and the matching properties then have no effect on it.

**Testing.** The [TestKit quickstart](guides/testkit-quickstart.md) has a failover test on your own routing file (Experimental, new in 1.7.0).

**In tests**, the router lives as long as the Spring context. Failures scripted in one test can open a breaker for the next, and a provider that asked for a wait (`Retry-After`) is passed over until it is over. Keep the breakers closed with settings no test reaches, and add `aether.routing.retry-after.max-wait=0s` if a test scripts such a wait:

```java
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "aether.routing.circuit-breaker.window=1000",
        "aether.routing.circuit-breaker.minimum-calls=1000"})
```

A test that is about these can start each scenario afresh instead: inject `AetherRouter` and call `router.forgetFailures()`. It closes every breaker, with nothing counted, and forgets the waits, for chat, streams and embeddings. Bulkheads are left alone: they hold only the calls in flight, which give their slots back when they end.

### Supported provider types

The starter builds the same adapters as the gateway for every provider `type` in `routing.yaml`:

| `type` | Adapter | `baseUrl` | Credentials |
| --- | --- | --- | --- |
| `openai` | OpenAI-compatible Chat Completions | optional; `https://api.openai.com/v1` | `apiKeyEnvVar` |
| `openai-compatible` | The same adapter, for a server you name | **required** | `apiKeyEnvVar` (optional) |
| `groq` | The same adapter with Groq's limits | optional; `https://api.groq.com/openai/v1` | `apiKeyEnvVar` (default `GROQ_API_KEY`) |
| `anthropic` | Anthropic Messages | optional; `https://api.anthropic.com/v1` | `apiKeyEnvVar` |
| `gemini` | Gemini API | optional; `https://generativelanguage.googleapis.com` | `apiKeyEnvVar` |
| `ollama` | Ollama | **required**, for example `http://localhost:11434` | `apiKeyEnvVar` (optional) |
| `bedrock` | Claude on Bedrock (InvokeModel) | optional; from `region` (required) | `credentials: static` (the `aws*EnvVar` settings) or `credentials: default` (AWS default chain) |
| `bedrock-converse` | Any Bedrock model through the Converse API | optional; from `region` (required) | `credentials: static` or `credentials: default` |
| `vertex` | Vertex AI; `publisher: anthropic` (default) for Claude, `publisher: google` for Gemini | optional; from `region` (required, as is `project`) | `credentials: static` (`serviceAccountEnvVar`) or `credentials: default` (Google Application Default Credentials) |
| `echo` | in-process echo, for tests | not used | none |
| `mock` (or no `type`) | client for the repository's `mock-provider` test server | **required** | none |

The OpenAI-compatible presets (`openrouter`, `mistral`, `deepseek`, `xai`, `together`, `cohere`) and `azure-openai` are built the same way; see [Providers](/docs/guides/providers/). The gateway and the starter share one built-in factory for all of them, so a type means the same thing in both.

A provider that leaves out a setting its type requires is a configuration error: the application fails to start with a message naming the provider, its type and the setting, for example `Provider 'local' of type 'ollama' requires 'baseUrl'`. That includes a provider with no `type`, which is a `mock` provider and needs the `mock-provider` server's `baseUrl`; for a stand-in that needs no server use `echo`. The full table, presets included, is [Required settings per provider type](/docs/guides/providers/#required-settings-per-provider-type).

A `type` that neither the built-in factory nor one of your own factories recognises is a configuration error: the application fails to start (and `RoutingPolicyRepository.reload()` throws, leaving the previous routing in place), and the error lists the built-in types. Earlier versions built such a provider as the mock adapter, so a typo like `antropic` only showed up as failing requests. See [Routing policy](/docs/design/routing-policy/) for each type's settings.

### Custom provider types

To add a provider type of your own, register a `ProviderAdapterFactory` bean. It is given each provider from `routing.yaml` and returns an adapter for the types it knows, or an empty result to decline:

```java
import com.aether.gateway.core.port.ProviderAdapterFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Optional;

@Configuration
class InHouseModels {

    @Bean
    ProviderAdapterFactory inHouseModelFactory() {
        return (provider, context) -> "in-house".equals(provider.type())
                ? Optional.of(new InHouseAdapter(provider.name(), provider.baseUrl(), context.apiKey()))
                : Optional.empty();
    }
}
```

```yaml
providers:
  house:
    type: in-house
    baseUrl: https://models.example.com   # optional: leave it out for an adapter that answers in-process
    apiKeyEnvVar: IN_HOUSE_API_KEY         # optional: resolved for you and passed as context.apiKey()
```

`InHouseAdapter` is your own implementation of `ProviderAdapter` (`providerName()`, `invoke(...)`, `invokeStreaming(...)`). `ProviderAdapterFactory`, `ProviderAdapter`, `ProviderDefinition` and `ProviderAdapterContext` are all in `aether-gateway-core`, which the starter already puts on your compile classpath.

How factories are consulted:

- **Your factories come first.** Every `ProviderAdapterFactory` bean is asked in order (`@Order` or `Ordered`), then the built-in factory. The first adapter returned wins, so a factory that accepts a built-in type such as `openai` replaces the built-in adapter for it. That is how a test swaps real providers for fakes.
- **Routes, failover, breakers and retries work unchanged.** A custom provider is a chain member like any other.
- **A `baseUrl`, when there is one, is still checked.** The same rule applies as for built-in types: it must not resolve to a private or reserved address unless its host is in `aether.security.allowed-provider-hosts`, and a link-local or cloud metadata address is refused whatever the allow-list says. A custom provider with no `baseUrl` is not checked, because it has no address.
- **`credentialsRef` is not available to custom types.** Stored credentials only apply to the built-in types that authenticate with a single API key. Use `apiKeyEnvVar`.
- **Only the standard provider settings are passed.** `ProviderDefinition` carries `name`, `type`, `baseUrl`, `apiKeyEnvVar` and the Bedrock, Vertex and Azure settings. Other keys you add under a provider in `routing.yaml` are ignored; read your own settings from Spring configuration.

`ProviderAdapterContext` is how a factory reads anything outside `routing.yaml`: `environmentVariable(name)`, `userHome()`, `clock()`, the already resolved `apiKey()`, the [`timeouts()`](/docs/guides/routing/#custom-provider-types) that hold for the provider being built, and `endpoints().validate(description, url)` for any extra URL (a token endpoint, say) that should pass the private-address check. That check is the strict one: `aether.security.allowed-provider-hosts` applies to provider base URLs only and never lets a token endpoint through. By default it reads the real process environment. Define your own `ProviderAdapterContext` bean to replace it, which keeps a test off the machine's environment variables and home directory:

```java
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import java.nio.file.Path;
import java.util.Map;

@TestConfiguration
class HermeticProviders {

    @Bean
    ProviderAdapterContext providerAdapterContext() {
        return ProviderAdapterResolver.systemContext()
                .withEnvironment(Map.of("IN_HOUSE_API_KEY", "test-key"))
                .withUserHome(Path.of("build/empty-home"));
    }
}
```

The built-in factory reads through the same context, so this also controls the variables the built-in types see (`OPENAI_API_KEY`, the AWS and Google credential chains, and so on). `ProviderAdapterResolver` is in `aether-gateway-router`; add that module to your test dependencies to use `systemContext()`, or construct a `ProviderAdapterContext` directly.

## Beans

| Bean | Default implementation |
| --- | --- |
| `ChatCompletionUseCase`, `ChatStreamUseCase` | `ResilientRouter`: walks the route's chain with per-provider circuit breakers, bulkheads and retries |
| `EmbeddingUseCase` | `ResilientEmbeddingRouter`, sharing the same breakers and bulkheads |
| `CachePort` | in-memory exact-match cache (bounded by `aether.cache.*`) |
| `QuotaPort` | in-memory quota adapter |
| `RequestLogPort` | in-memory request log (last 10,000 entries) |
| `CostModelPort` | the gateway's built-in price list, behind the file `aether.cost-model.location` names, if any |
| `CostEstimator` | prices an answer with that `CostModelPort` ([below](#what-an-answer-cost)) |
| `ProviderCredentialStorePort`, `ProviderCredentialVault` | in-memory encrypted credential store and the vault `credentialsRef` providers read from, sealed with `aether.credentials.master-key` |
| `CircuitBreakerRegistry`, `BulkheadRegistry`, `RetryBackoff` | built from the [resilience settings](#resilience-and-timeouts) |
| `RoutingPolicyRepository`, `InstantSource` | the same as the gateway |
| `AetherRouter` | the starter's own router, for wrapping a use case instead of replacing it (below) |

### Replacing a bean

Define your own bean of any type in the table and the starter's backs off; no `@Primary` is needed. `AetherRouter` is there to be wrapped; the one reason to define it is to put other use cases under everything that wraps it, with `AetherRouter.of(...)`, as the test slice does.

The three use cases back off one by one. A single bean that implements all three, such as the TestKit's `AetherTestGateway` in a test configuration, replaces all three; a bean that implements only `ChatCompletionUseCase` replaces that one, and streaming and embeddings stay on the starter's router. When all three are replaced the starter builds no router and does not read `routing.yaml`, so a test on the TestKit gateway needs neither the file nor the provider hosts in it. To test the application on its own `routing.yaml` with scripted providers, use [`@AetherSpringTest`](guides/testkit-spring.md).

To wrap the starter's implementation rather than replace it, take it from `AetherRouter`, which holds the starter's three use cases and implements none of them:

```java
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.starter.AetherRouter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class LoggedChat {

    private static final Logger log = LoggerFactory.getLogger(LoggedChat.class);

    @Bean
    ChatCompletionUseCase chat(AetherRouter router) {
        ChatCompletionUseCase delegate = router.chatCompletion();
        return request -> {
            log.info("Asking {}", request.model());
            return delegate.complete(request);
        };
    }
}
```

`AetherRouter` is in `com.aether.gateway.starter`, with `chatCompletion()`, `chatStream()` and `embedding()`. A lambda implements only `complete(request)`; if your callers also pass a `ProviderAttemptObserver`, write a class and override `complete(request, attempts)` too, or the observer is dropped.

## Calling the model

### The types you use

The starter puts a few hundred types on your compile classpath. These are the ones an application calls the model with:

| Package | Types |
|---|---|
| `com.aether.gateway.core.port` | the use cases you inject: `ChatCompletionUseCase`, `ChatStreamUseCase`, `EmbeddingUseCase`; and `ProviderAttemptObserver` |
| `com.aether.gateway.core.domain` | the request: `ChatCompletionRequest` and its builder, `ChatMessage`, `Attachment`, `ToolChoice`, `ResponseFormat`; the answer: `ProviderResponse`, `StreamCollector`, `ToolCall`, `Usage`, `RequestParameter`; and `EmbeddingRequest`, `EmbeddingOutcome` |
| `com.aether.gateway.core.domain.cost` | `CostEstimator`, `CostEstimate` |
| `com.aether.gateway.starter` | `AetherRouter`, to [wrap a use case](#replacing-a-bean) |

Every example on this page is compiled and run by the build; only the `package` line is left out. The builder, `ChatMessage`'s factory methods, `ToolChoice`, `StreamCollector` and `Completion.message()` are new in 1.7.0 and [Experimental](guides/feature-status.md#experimental).

### Calling a use case

```java
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import org.springframework.stereotype.Service;

@Service
record Assistant(ChatCompletionUseCase chat) {

    String ask(String question) {
        ChatCompletionRequest request = ChatCompletionRequest.builder("smart")   // a route alias in routing.yaml
                .system("You are the assistant of an online shop. Answer briefly.")
                .user(question)
                .temperature(0.2)
                .maxTokens(500)
                .build();

        return switch (chat.complete(request)) {
            case ProviderResponse.Completion answer -> answer.message().content();
            case ProviderResponse.ProviderError error -> throw new IllegalStateException(error.errorCode() + ": " + error.message());
            case ProviderResponse.StreamChunk chunk -> throw new IllegalStateException("only a stream has chunks");
        };
    }
}
```

`complete` returns what happened as a value: a `Completion`, or a `ProviderError` with an `errorCode()`, a `message()` and an `httpStatus()` when no provider on the route could answer. It throws only for a mistake in the program.

`answer.message()` is what the model said: `content()` is its text and `toolCalls()` the tools it asks for. `answer.response()` has the rest of the provider's reply, such as the finish reason of `choices().getFirst()` and `usage()`.

### Building a request

A request needs a model and at least one message; `build()` throws an `IllegalStateException` that says what is missing, and refuses two tools of one name and a tool result that no earlier message asked for. A value out of range, and a tool or parameters schema that is not JSON, is refused by the method that sets it. What you leave out is not sent, and the provider's default applies.

| To set | Call |
|---|---|
| The conversation, in order | `system(text)`, `user(text)`, `user(text, attachments...)`, `assistant(text)`, `message(chatMessage)`, `messages(history)` |
| Tools | `tool(name, description, parametersSchemaJson)`, or `tool(definitionJson)` for a definition in the OpenAI format; `toolChoice(ToolChoice.REQUIRED)`; `parallelToolCalls(false)`; `toolResults(answer, runTool)` |
| The form of the answer | `responseFormat(new ResponseFormat.JsonSchema(name, schemaJson, true))`, `maxTokens(n)`, `stop(texts...)` |
| Sampling | `temperature(t)`, `topP(p)`, `topK(k)`, `seed(n)`, `frequencyPenalty(p)`, `presencePenalty(p)`, `logitBias(map)` |
| Reasoning | `reasoningEffort("low")` or `reasoningBudget(tokens)` |
| What to do about a parameter the provider lacks | `strictParameters()` ([below](#parameters-a-provider-lacks)) |
| Cost reporting | `attribution(new RequestAttribution(customerId, featureId))` |

The builder is immutable: every method returns a new one. Keep the common part of your requests in a constant and start each request from it, but do not ignore a returned builder. `request.toBuilder()` starts from a request you already have. The record's constructors still work.

An image or a document goes with the question: `user("What is broken here?", Attachment.fromUrl(Attachment.Kind.IMAGE, url))`, or `Attachment.inline(kind, mediaType, base64)` for data of your own.

### Streaming

`ChatStreamUseCase` returns a `java.util.concurrent.Flow.Publisher` of chunks. `StreamCollector` reads it: it hands you the text as it arrives, and with the last chunk returns what `complete` would have returned for the same request, tool calls put back together from their fragments included.

```java
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.StreamCollector;
import com.aether.gateway.core.port.ChatStreamUseCase;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.function.Consumer;

@Service
record StreamingAssistant(ChatStreamUseCase chatStream) {

    ProviderResponse ask(String question, Consumer<String> onText) {
        ChatCompletionRequest request = ChatCompletionRequest.builder("smart").user(question).streamed().build();

        return StreamCollector.onText(onText)          // each piece of text, as it arrives
                .within(Duration.ofMinutes(2))         // optional: a limit on the whole stream
                .collect(chatStream.stream(request));  // waits for the answer: a Completion or a ProviderError
    }
}
```

- **Threads.** `collect` blocks until the last chunk has arrived, or the stream has failed, and calls the listener on the calling thread, so the listener may block and may use thread-locals. `collectAsync(stream)` returns a `CompletableFuture<ProviderResponse>` at once and calls the listener on the thread that carries the stream, where it must not block.
- **Pace.** The next chunk is asked for when the listener returns. A slow listener slows the stream down; nothing piles up in memory, and its time does not count as the provider's silence.
- **A failure part way.** Once text has arrived the router cannot fail over. The listener has the text so far, and the result is a `ProviderError`, for example `provider_connection_lost`. The error has all that `complete` would say about it, such as the `retryAfter()` a provider asked for and who it `endedBy()`.
- **A whole answer stays an answer.** It is returned as soon as its last chunk has arrived, usage included, and the stream is cancelled. A provider that then keeps the connection open, loses it or sends more changes nothing: that is no timeout and no error, with or without `within`. Two limits:
  - **A listener far behind.** Up to 256 chunks are read ahead of your listener. If the connection is lost while more than that are waiting, those beyond it are lost too, and the result is an error.
  - **A server that never says it is done.** An OpenAI-compatible server that gives a finish reason but never sends `[DONE]` has not ended its answer, because the usage may still follow. If it closes the connection properly, the answer is complete. If it keeps the connection open, the result is `provider_timeout` once `stream-idle` is over; if the connection is lost, it is `provider_connection_lost`.
- **Half an answer is never an answer.** A stream that stops without saying that it is complete is a `provider_connection_lost` error, whatever had arrived. A tool call whose arguments are not complete JSON, for example because the answer reached its token limit, is a `provider_invalid_response` error, so you never run a tool on half its arguments.
- **Stopping early.** The provider call is cancelled, which also stops the tokens it would bill, when the listener throws (the exception reaches your code), when the time set with `within` is over before the last chunk has arrived (`stream_timeout`), when the thread in `collect` is interrupted (`request_cancelled`; the thread stays interrupted), and when the future of `collectAsync` is cancelled.
- **The model's name.** Streams do not say what the provider calls its model, so `response().model()` is the same as `servedModel()`.
- **Reactor.** The starter has Reactor at run time only. To compose streams with it, add `io.projectreactor:reactor-core` to your own dependencies and use `JdkFlowAdapter.flowPublisherToFlux(stream)`.

To send the text on as server-sent events from Spring MVC, call `collect` on a task executor thread and send each piece from the listener; the [support assistant sample](../examples/support-assistant/README.md) does.

### Tools

Describe a tool with its name, what it does and a JSON Schema for its arguments. Aether translates the description, the calls and the results for each provider, so the same code works on all that support tools. The model does not run the tool: it answers with `toolCalls()`, you run them and send the results back, and it goes on from there.

```java
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.StreamCollector;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import org.springframework.stereotype.Service;

import java.util.function.Consumer;
import java.util.function.Function;

@Service
class OrderAssistant {

    private static final int MAX_TOOL_ROUNDS = 5;

    private final ChatCompletionUseCase chat;
    private final ChatStreamUseCase chatStream;
    private final Orders orders;

    OrderAssistant(ChatCompletionUseCase chat, ChatStreamUseCase chatStream, Orders orders) {
        this.chat = chat;
        this.chatStream = chatStream;
        this.orders = orders;
    }

    String ask(String question) {
        return converse(requestFor(question), chat::complete, MAX_TOOL_ROUNDS);
    }

    String askStreamed(String question, Consumer<String> onText) {
        StreamCollector collector = StreamCollector.onText(onText);
        return converse(requestFor(question), request -> collector.collect(chatStream.stream(request)), MAX_TOOL_ROUNDS);
    }

    private static ChatCompletionRequest requestFor(String question) {
        return ChatCompletionRequest.builder("smart")
                .system("Answer questions about orders. Look the order up, never guess.")
                .user(question)
                .tool("lookup_order", "Look up the status of an order by its id", """
                        {"type": "object", "properties": {"id": {"type": "string"}}, "required": ["id"]}""")
                .build();
    }

    private String converse(ChatCompletionRequest request, Function<ChatCompletionRequest, ProviderResponse> model, int roundsLeft) {
        ProviderResponse.Completion answer = switch (model.apply(request)) {
            case ProviderResponse.Completion completion -> completion;
            case ProviderResponse.ProviderError error -> throw new IllegalStateException(error.errorCode() + ": " + error.message());
            case ProviderResponse.StreamChunk chunk -> throw new IllegalStateException("only a stream has chunks");
        };
        if (answer.message().toolCalls().isEmpty()) {
            return answer.message().content();
        }
        if (roundsLeft == 0) {
            throw new IllegalStateException("The model keeps asking for tools");
        }
        ChatCompletionRequest withResults = request.toBuilder().toolResults(answer.message(), this::run).build();
        return converse(withResults, model, roundsLeft - 1);
    }

    /** The result goes back to the model as JSON; so does a problem, which the model can explain or correct. */
    private String run(ToolCall call) {
        return switch (call.functionName()) {
            case "lookup_order" -> orders.lookUp(call.argumentsJson());
            default -> "{\"error\": \"unknown tool\"}";
        };
    }
}
```

`Orders` is your own code. A `ToolCall` has the `functionName()` and the arguments as JSON text, `argumentsJson()`; read them with your JSON library and expect them to be wrong now and then, as a model wrote them.

- **Every call needs a result.** An answer can hold several calls, and providers refuse a conversation in which one is left without a result. `toolResults` adds the answer and one result for each of its calls. If you gather results in another way, add the answer with `message(answer.message())` and then one `toolResult(call, json)` per call.
- **Pass the answer's message on as it is.** It can hold signed reasoning that the provider wants back.
- **A failed tool is a result too.** Send the problem back, and the model can explain it or try again. A tool function that returns null is refused by name.
- **Limit the rounds**, as above. `toolChoice(ToolChoice.REQUIRED)` on a request that is repeated in a loop never lets the model finish.
- **Both forms give the same answer.** `ask` and `askStreamed` differ only in how one request is made.

### What an answer says

A `Completion` also says how the call was routed: `servedByProvider()`, `failoverChain()` (the providers tried, in order) and `upstreamAttempts()`, the number of calls made to providers for the request on every provider tried, retries and failovers included. A call that was retried once on the primary and then answered by the fallback has `upstreamAttempts() == 3`. A provider skipped because its circuit was open was not called and is not counted. `ProviderError`, `EmbeddingOutcome.Success` and a stream's `StreamAttribution` have the same accessor, and the gateway reports the same number ([attempt counts](guides/routing.md#attempt-counts)).

`servedModel()` is the model that provider was called with, as your `routing.yaml` names it; `response().model()` is what the provider calls it, often a dated snapshot.

### Parameters a provider lacks

Not every provider has every optional parameter (`topK`, `seed`, `frequencyPenalty`, `logitBias` and so on). One the provider that answered has no equivalent for is left out, and `ignoredParameters()` on `Completion` and `StreamAttribution` names it; `ProviderAttempt` does so for every attempt but one: a provider that could not be built when the routing file was loaded is built by the first try that calls it, and that try is announced before anybody can say what the provider ignores, so it names none. The answer does name them. To have such providers passed over, together with those that would change a value to fit their range, and the call refused with `unsupported_parameter` when none is left, make the request strict:

```java
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import org.springframework.stereotype.Service;

@Service
record StrictAssistant(ChatCompletionUseCase chat) {

    ProviderResponse sameAnswerEveryTime(String question) {
        return chat.complete(ChatCompletionRequest.builder("smart")
                .user(question)
                .seed(7)
                .frequencyPenalty(0.5)
                .strictParameters()
                .build());
    }
}
```

[What each provider type supports](guides/api.md#sampling-and-output-length) is in the API guide. A `ProviderAdapter` of your own overrides `ignoredParameters(request)` to say what it leaves out; by default it reports the penalties, `logitBias` and `parallelToolCalls`, which adapters written before those existed cannot know.

The older `attemptCount()` is deprecated and will be removed in 2.0. For a chat completion it holds only the tries on the provider that answered (1 in the example above), or the number of providers tried when none did; for embeddings it is the same number as `upstreamAttempts()`.

### What an answer cost

An answer carries everything its price depends on, and the `CostEstimator` bean does the sum. This logs who answered, the tokens, the cost and any parameter that was left out:

```java
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.cost.CostEstimator;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Optional;

@Service
class PricedAssistant {

    private static final Logger log = LoggerFactory.getLogger(PricedAssistant.class);

    private final ChatCompletionUseCase chat;
    private final CostEstimator costs;

    PricedAssistant(ChatCompletionUseCase chat, CostEstimator costs) {
        this.chat = chat;
        this.costs = costs;
    }

    ProviderResponse ask(ChatCompletionRequest request) {
        ProviderResponse response = chat.complete(request);
        if (response instanceof ProviderResponse.Completion answer) {
            Usage usage = answer.response().usage();
            Optional<BigDecimal> usd = costs.estimate(answer).amountUsd();
            log.info("{}/{} used {} tokens, cost {}, ignored {}", answer.servedByProvider(), answer.servedModel(),
                    usage.totalTokens(), usd.map(cost -> cost + " USD").orElse("unknown"), answer.ignoredParameters());
        }
        return response;
    }
}
```

A stream that a [`StreamCollector`](#streaming) has read is priced the same way: the answer it returns is a `Completion` like any other. If you read the `Flow.Publisher` yourself, `costs.estimate(stream)` prices it once it has ended, because providers report usage with the last chunk, and `AttributedStream.attributionOf(stream)` has the provider, the model, the usage and the attempts.

`CostEstimator` and `CostEstimate` are in `com.aether.gateway.core.domain.cost`. An estimate is one of three things, and `amountUsd()` reads all of them:

| `CostEstimate` | When | `amountUsd()` |
|---|---|---|
| `Estimated(usd)` | the model has a price and the provider reported usage | the amount, a `BigDecimal` in US dollars |
| `CacheHit()` | the answer came from a cache, so no provider was called | zero |
| `Unknown(reason)` | no price for that provider and model, an entry with a price missing or negative, or no usage reported | empty, never zero |

For an answer that took several calls, such as a tool loop, `CostEstimate.total(costs)` adds them up; one unknown part makes the total unknown. The router has no cache and never reports a cache hit. If you keep answers yourself, in `CachePort` for example, return them as `Completion.fromCache(response)` and they are priced as one.

**Where prices come from.** The starter has the [gateway's price list](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/aether-gateway/cost-model.yaml) built in: vendors' standard list prices at the time of the release. For a model it does not have, or a rate of your own, point `aether.cost-model.location` at a file with just those entries. Your file is asked first, and the built-in list still prices everything it leaves out:

```yaml
models:
  - provider: "*"             # any provider name in routing.yaml, or one of them
    model: gpt-5-mini         # the chain member's model, not the route alias
    inputPricePerMillion: 0.20
    outputPricePerMillion: 1.60
  - provider: ollama
    model: llama3.2
    inputPricePerMillion: 0
    outputPricePerMillion: 0
```

Give every entry both prices, and write `0` for a price of nothing; only an embedding model needs no output price. An entry with a price missing or negative is logged as a warning when the file loads and makes the cost unknown; the built-in price does not take its place.

To use only your own prices, define your own `CostModelPort` bean. If you have several, mark one `@Primary`; without one there is no `CostEstimator` bean unless you define it. The file format, prompt-cache prices included, is described in [Cost model](design/cost-model.md). The estimate covers the call that answered, at the standard rate: not failed attempts, batch or service-tier rates, or taxes.

A stream is a call only once it is subscribed to. Until then no provider is called, nothing is counted and no limit runs, and each subscription is a request of its own. A request that cannot be made, such as one with tools for a provider that has none, fails the subscription; `stream(...)` itself does not throw for it, and a `StreamCollector` returns it as a `ProviderError`.

### Tracing

Calls to providers run on threads of their own. The span or observation that is current where you call `complete(...)`, or where you subscribe to a stream, is current there too, on every retry and failover, so the spans of a tracing agent or of an instrumented HTTP client join your trace. This works with Micrometer Observation and with OpenTelemetry, if your application has it, and needs no setting. If you subscribe on a thread that does not have the span, bring it there first, with `spring.reactor.context-propagation=auto` for instance.

### Watching attempts

To log or count every attempt at a provider, retries and failovers included, pass a `ProviderAttemptObserver`. You do not need one to learn who answered or what it cost.

```java
import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
class WatchedAssistant {

    private static final Logger log = LoggerFactory.getLogger(WatchedAssistant.class);

    private static final ProviderAttemptObserver LOG_FAILURES = attempt -> outcome -> {
        if (!AttemptOutcome.served().equals(outcome)) {
            log.warn("Attempt {} on {}/{} {}: {}", attempt.number(), attempt.provider(), attempt.model(),
                    outcome.outcome(), outcome.errorType().orElse("unknown"));
        }
    };

    private final ChatCompletionUseCase chat;

    WatchedAssistant(ChatCompletionUseCase chat) {
        this.chat = chat;
    }

    ProviderResponse ask(ChatCompletionRequest request) {
        return chat.complete(request, LOG_FAILURES);
    }
}
```

A provider that is passed over, for an open circuit say, is reported too, streamed or not; `outcome.reachedAProvider()` is `false` for it, and `outcome.triedTheProvider()` says whether it is in the failover chain all the same. The outer function runs when an attempt starts, the inner one once when it ends, with the outcome `served`, `failed_over` (another attempt follows) or `failed` (the call ends with it).

- **Threads.** For a call that is not streamed, both run on the calling thread. For a stream they run on whichever thread carries the stream at that moment, so do not rely on thread-locals and publish what you collect safely. The attempts of one call are reported one after another. On a strict request whose only providers left are yet to be built, the end of an attempt can come after the start of the next: `endedEarlier(outcome, ago)` on the object returned for the attempt says how long before it really ended, and calls `ended(outcome)` unless you override it. One observer passed to several calls hears them all, possibly at once.
- **Do not block.** The router waits for the observer to return.
- **Failures.** An observer that throws, or returns `null`, does not fail the request: the router logs a `WARN` (logger `com.aether.gateway.core.port.ProviderAttemptObserver`) and carries on. The first failure of an observer class is logged with its stack trace; after that there is at most one line a minute, with the number of failures since the last. Up to 1.6.0 the exception reached the caller.

The [support assistant sample](../examples/support-assistant/README.md) is a complete application on the starter: a REST endpoint and a streaming one, a primary and a fallback provider, a tool the model can call with the tool loop in the application, token usage and estimated cost per answer, and tests written with the [TestKit](guides/testkit.md) and its [Spring test slice](guides/testkit-spring.md). It runs with no provider key and is built and started in CI on Java 21.

A smaller one, `SampleApplication`, lives in the starter's tests (`aether-spring-boot-starter/src/test/java/com/aether/gateway/starter/sample`). Its test starts two stub providers, takes the first one down, and checks that the answer comes from the second, configured only through `application.yml` and `routing.yaml`.

## Spring AI

An application written against Spring AI does not have to call these beans directly. Add the optional `aether-spring-ai` module next to the starter and it registers a Spring AI `ChatModel` and `EmbeddingModel` on top of them, so `ChatClient`, tool calling, structured output and streaming go through the router, with a route alias as the model name:

```kotlin
implementation("io.github.ashish-codejourney:aether-spring-ai:<version>")
```

```java
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

@Service
record ChatClientAssistant(ChatClient.Builder chatClientBuilder) {

    String ask(String question) {
        return chatClientBuilder.build().prompt().user(question).call().content();
    }
}
```

See the [Spring AI guide](guides/spring-ai.md) for the dependencies, what is mapped and what is not. [Experimental](guides/feature-status.md#experimental); first published with 1.7.0.

## What this first version does not do

- **Cache and quota are not applied automatically.** The cache, quota and request log are available as beans, but the use cases do not consult them on their own: in the gateway that composition happens in the HTTP layer, which the starter leaves out. Call them around your own calls for now; a composed use case is a follow-up. The cost of an answer is [one call](#what-an-answer-cost), but nothing adds costs up or enforces a budget.
- **No durable or shared stores.** The starter keeps JDBC drivers, Redis, Postgres and the ONNX embedding model [off your classpath](#what-it-adds-to-your-classpath) and wires in-memory adapters only. Shared breaker hints, durable quotas and the semantic cache are a follow-up, to be auto-configured with `@ConditionalOnClass` / `@ConditionalOnBean` when the application already has those connections.
- **No Spring AI in the starter itself.** The starter does not bring Spring AI and an ArchUnit test keeps it out; a `ChatModel` and an `EmbeddingModel` on these beans come from the optional [`aether-spring-ai`](#spring-ai) module.
- **Placeholders in `routing.yaml`.** A text value may use `${NAME}` and `${NAME:default}`, resolved against the Spring environment, so a base URL, a model or a region can come from a property or an environment variable: `baseUrl: ${support.ollama-url:http://localhost:11434}`. A placeholder never expands a credential or one of the starter's own `aether.*` and `spring.*` properties, and `aether.security.allowed-routing-placeholders` can limit placeholders to the names you list. The rules are in the [routing guide](/docs/guides/routing/#placeholders-in-routingyaml). The order of a chain is not a text value: use one route per order, as the sample application does.
- **No hot reload endpoint.** `RoutingPolicyRepository.reload()` can be called from your own code; there is no admin API.
