---
title: Spring AI
description: "Use Spring AI's ChatClient, tool calling, structured output and EmbeddingModel on Aether's in-process routing: one ChatModel with failover, retries and circuit breakers across every provider a route lists."
sidebar:
  order: 14
  badge:
    text: Experimental
    variant: caution
---

`aether-spring-ai` gives a Spring AI application a `ChatModel` and an `EmbeddingModel` that go through Aether's router instead of one provider's client. The model name is an Aether **route**, so a single `ChatClient` gets failover, retries, circuit breakers and bulkheads across every provider that route lists, of any [provider type](providers.md), and the application code stays plain Spring AI.

[Experimental](feature-status.md#experimental) · New and not yet released. The API may change in a minor release. [What it does not carry](#what-it-does-not-carry) is listed below.

## Adding it

It is released together with the [Spring Boot starter](../spring-boot-starter.md), under the same version and the same Java requirement (Spring Boot 4.1, Java 21 or newer). It is first published with the release after 1.6.0; until then, build it locally with `./gradlew publishToMavenLocal` in `aether-gateway/`.

```kotlin
dependencies {
    implementation("io.github.ashish-codejourney:aether-spring-boot-starter:<version>")
    implementation("io.github.ashish-codejourney:aether-spring-ai:<version>")

    // Spring AI's ChatClient and the auto-configuration of ChatClient.Builder
    implementation(platform("org.springframework.ai:spring-ai-bom:2.0.0"))
    implementation("org.springframework.ai:spring-ai-client-chat")
    implementation("org.springframework.ai:spring-ai-autoconfigure-model-chat-client")
    implementation("org.springframework.ai:spring-ai-autoconfigure-model-tool")
}
```

- **The starter** provides the router. `aether-spring-ai` does not depend on it: it needs only the gateway's port interfaces, so it also runs on the [TestKit](testkit.md)'s gateway.
- **`aether-spring-ai`** brings `aether-gateway-core`, Spring AI's model API (`spring-ai-model`) and its exception types (`spring-ai-retry`). It brings no provider client and no `ChatClient`.
- **Spring AI 2.0** is the line for Spring Boot 4.1. The module is built and tested against 2.0.0. Do not add a Spring AI provider starter (`spring-ai-starter-model-openai` and the like) for the providers Aether routes to: Aether calls them itself.
- **`ChatClient`** is Spring AI's. The last three lines are only needed if you use it; without the two auto-configuration artifacts, build one yourself with `ChatClient.create(chatModel)`.

## A first application

`routing.yaml`, as for the [starter](../spring-boot-starter.md#configuration):

```yaml
providers:
  primary:
    type: openai
    apiKeyEnvVar: OPENAI_API_KEY
  fallback:
    type: anthropic
    apiKeyEnvVar: ANTHROPIC_API_KEY
routes:
  - alias: support
    chain:
      - provider: primary
        model: gpt-4o
      - provider: fallback
        model: claude-sonnet-4-5
```

`application.yml`:

```yaml
aether:
  routing:
    location: classpath:routing.yaml
  spring-ai:
    chat:
      options:
        model: support
```

The application:

```java
@Service
class SupportAssistant {

    private final ChatClient chat;

    SupportAssistant(ChatClient.Builder builder) {
        this.chat = builder.defaultSystem("You are a support agent").build();
    }

    String answer(String question) {
        return chat.prompt().user(question).call().content();
    }

    Flux<String> answerStreaming(String question) {
        return chat.prompt().user(question).stream().content();
    }
}
```

When `primary` is down, `answer` returns what `fallback` said. Nothing in the class knows there are two providers.

A runnable version, `SupportApplication`, is in the module's tests (`aether-spring-ai/src/test/java/com/aether/gateway/springai/sample`). Its test answers from the fallback provider while the primary is down, streams a reply and completes a tool call, with both providers scripted in-process. The standalone [support assistant sample](../../examples/support-assistant/README.md) does not use this module yet: it calls the starter's use cases directly.

## The model is a route

Wherever Spring AI takes a model name, give an Aether route alias. The provider's own model name stays in `routing.yaml`.

```java
chat.prompt().user(question)
        .options(AetherChatOptions.builder().model("fast").maxTokens(256))
        .call().content();
```

Options are resolved in this order:

1. A prompt with no options uses the model's defaults (`aether.spring-ai.chat.options.*`).
2. Options given through `ChatClient`, or as any Spring AI `ChatOptions`, are laid over the defaults: what the call sets wins, what it leaves out comes from the defaults.
3. `AetherChatOptions` passed directly in a `Prompt` are used as given. Only a missing model is taken from the defaults.

A call with no model anywhere is refused with an `IllegalArgumentException` before any provider is called.

## What is mapped

### Messages

| Spring AI | Sent to the provider as |
|---|---|
| `SystemMessage` | a `system` message |
| `UserMessage` text | a `user` message |
| `UserMessage` media, `image/*` | an image attachment, inline (base64) or by URL |
| `UserMessage` media, `application/pdf` | a document attachment, inline or by URL |
| `AssistantMessage` text and tool calls | an `assistant` message with its tool calls |
| `ToolResponseMessage` | one `tool` message per tool response, with its tool call id |

### Options

| Option | Notes |
|---|---|
| `model` | An Aether route alias |
| `temperature`, `topP`, `topK`, `maxTokens`, `stopSequences`, `frequencyPenalty`, `presencePenalty` | |
| `seed`, `logitBias`, `parallelToolCalls` | `AetherChatOptions` only |
| `strictParameters` | `AetherChatOptions` only: `true` refuses a call rather than have a provider ignore one of its options (below) |
| `toolCallbacks`, and tools given to `ChatClient` | Sent as function definitions: name, description and input schema |
| `toolChoice` | `AetherChatOptions` only: `AetherToolChoice.AUTO`, `NONE`, `REQUIRED` or `AetherToolChoice.function("name")` |
| `outputSchema` (Spring AI's `StructuredOutputChatOptions`) | A strict JSON schema response format |
| `responseFormat` | `AetherChatOptions` only: text, JSON object or JSON schema |
| `toolContext` | Used by Spring AI when it runs a tool; not sent to the provider |

Aether's adapters translate each option to the provider's API where it has an equivalent ([the table](api.md#sampling-and-output-length)). An option the provider that answered has no equivalent for is left out and named in the response's metadata:

```java
ChatResponse response = chat.prompt().user(question)
        .options(AetherChatOptions.builder().seed(7L).frequencyPenalty(0.5))
        .call().chatResponse();

List<String> ignored = response.getMetadata().get(AetherMetadata.IGNORED_PARAMETERS); // [seed, frequency_penalty] when Claude answered
```

With `strictParameters(true)` the router passes over providers that would ignore an option. When none on the route supports them all, the call fails with an `AetherNonTransientAiException` (`unsupported_parameter`) before any provider is called.

### Responses

| Aether | Spring AI |
|---|---|
| answer text | `AssistantMessage` text |
| tool calls | `AssistantMessage.getToolCalls()` |
| finish reason | `ChatGenerationMetadata.getFinishReason()`, in the OpenAI vocabulary every adapter normalises to (`stop`, `length`, `tool_calls`). An answer the provider's filter blocked is [an error](routing.md#when-a-provider-blocks-content), `content_filtered`, not a finish reason |
| usage | `ChatResponseMetadata.getUsage()`: prompt, completion and total tokens, cache read and write tokens; `getNativeUsage()` is Aether's `Usage` |
| the provider's model name | `ChatResponseMetadata.getModel()` (calls only; a streamed response has none) |
| response id | `ChatResponseMetadata.getId()` |
| the provider that answered | `response.getMetadata().get(AetherMetadata.PROVIDER)` |
| the model that provider was called with, as `routing.yaml` names it | `AetherMetadata.MODEL` |
| whether the answer came from a cache; always `false` on the starter's own router, which has none (chat only) | `AetherMetadata.CACHE_HIT` |
| calls made to providers for the request (retries and failovers included), and the providers tried in order | `AetherMetadata.ATTEMPTS`, `AetherMetadata.FAILOVER_CHAIN` |
| options the provider that answered has no equivalent for | `AetherMetadata.IGNORED_PARAMETERS`, a `List<String>` of chat completions API names; empty when there are none |

### What a response cost

`AetherMetadata.estimatedCost` prices a chat response with the starter's `CostEstimator` bean and its [built-in price list](../spring-boot-starter.md#what-an-answer-cost):

```java
ChatResponse response = chat.prompt().user(question).call().chatResponse();
Optional<BigDecimal> usd = AetherMetadata.estimatedCost(response, costEstimator).amountUsd();   // empty: not known
```

It is the cost of one model call. When `ChatClient` runs tools it makes several and returns the response of the last, so this is the cost of that last call, not of the whole loop. For a stream, pass the last response: it is the one that carries the usage.

## Tool calling

Tools work the way they do with any Spring AI model. `ChatClient` sends the tool definitions, the provider answers with tool calls, Spring AI runs your methods and sends the results back, and the model answers.

```java
class Orders {

    @Tool(name = "lookup_order", description = "Looks up the status of an order")
    String lookupOrder(int orderId) {
        return "shipped";
    }
}

String answer = chat.prompt().user("Where is order 42?").tools(new Orders()).call().content();
```

Each step of that loop is a routed call of its own, so the request that carries a tool result can be answered by a different provider than the one that asked for the tool.

Spring AI binds a tool call's arguments to the method's parameters by name. Spring Boot's Gradle plugin and `spring-boot-starter-parent` compile with `-parameters`, which keeps the names; a build without them has to pass the flag itself, or the call fails inside Spring AI when it converts the arguments.

## Streaming

`stream()` emits each chunk when the provider sends it. Nothing is sent to a provider before the `Flux` is subscribed to, every subscription is a call of its own, and cancelling the subscription cancels the provider call.

- The finish reason and the usage arrive on the last response.
- Tool calls arrive whole, on the last response. Providers stream them in fragments; the module assembles them, because Spring AI does not.
- Failover happens before the first chunk. Once a stream has started the router cannot switch providers, so a stream that is lost midway ends with an error.

## Structured output

Spring AI's default structured output (format instructions in the prompt, `entity(...)` on the reply) works unchanged. To have the provider enforce the schema, turn on Spring AI's native structured output:

```java
OrderStatus status = chat.prompt().user("Where is order 42?")
        .advisors(AdvisorParams.ENABLE_NATIVE_STRUCTURED_OUTPUT)
        .call()
        .entity(OrderStatus.class);
```

The schema is sent as a strict JSON schema response format, which Aether's adapters translate for each provider that has one.

## Embeddings

`AetherEmbeddingModel` is Spring AI's `EmbeddingModel` on Aether's embedding router. The model is again a route; a provider on it with no embeddings API is skipped.

```yaml
aether:
  spring-ai:
    embedding:
      options:
        model: embed
        dimensions: 1024
```

```java
float[] vector = embeddingModel.embed("How long do refunds take?");
```

`dimensions()` returns the configured value. When none is configured it embeds one short text to measure the size, once, and remembers the answer.

## When a call fails

The model throws Spring AI's two exception types, so retry and error handling written for Spring AI keeps working:

| Exception | When |
|---|---|
| `AetherTransientAiException` (a `TransientAiException`) | What the router itself treats as retryable: every provider on the route failed or was unavailable (`no_healthy_provider`), a 408, a 429 rate limit or a 5xx, or a stream that was lost or malformed midway |
| `AetherNonTransientAiException` (a `NonTransientAiException`) | Any other 4xx: a request the provider rejected, an unknown route (`unknown_route`), a route with no provider that can embed (`embeddings_not_supported`). Also a denial the gateway would repeat on every retry, although it is a 429: see below |
| `IllegalArgumentException` | The call itself cannot be sent: no model, or an option or content the module [does not carry](#what-it-does-not-carry) |

Both exception types implement `AetherFailure`:

```java
try {
    return chat.prompt().user(question).call().content();
} catch (TransientAiException e) {
    if (e instanceof AetherFailure failure) {
        log.warn("{} after trying {}", failure.errorCode(), failure.failoverChain());
    }
    throw e;
}
```

`errorCode()`, `httpStatus()`, `failoverChain()` and `retryAfter()` (how long the providers asked to be [left alone](routing.md#when-a-provider-says-how-long-to-wait), when they said) are shortcuts into `error()`, Aether's `ProviderError`. For a streamed call the exception's cause is the router's original `ProviderStreamException`.

A 429 is not always a rate limit, so the error code decides which of the two it is, not the status alone:

| Error code | Exception | Why |
|---|---|---|
| a provider's own 429 (reported as `no_healthy_provider` once every provider on the route has been tried) | transient | The provider's limit resets |
| `rps_exceeded`, `concurrency_exceeded` | transient | The gateway's own rate and concurrency limits free up by themselves |
| `quota_store_unavailable`, `session_store_unavailable` | transient | The store comes back |
| `budget_exceeded`, `customer_budget_exceeded`, `session_budget_exceeded`, `run_budget_exceeded` | non-transient | A spent budget is still spent on the next attempt |
| `session_turn_limit`, `run_step_limit`, `tool_loop_detected` | non-transient | The session or run has reached its limit |

The gateway-side codes appear when a quota or session guard sits in front of the use cases, as it does in the [TestKit](testkit.md#budgets-and-quotas)'s gateway; the starter's own beans do not apply one.

A provider that does not answer within the gateway's [limits](routing.md#timeouts) is cut and failed over like any other failure. When no provider is left after a timeout, or the request has used up its time, the model throws a transient failure with the code `provider_timeout` (504) whose message names the provider and the limit.

The model does not retry. By the time it throws, the router has already retried each provider and failed over along the route, so wrapping it in another retry multiplies attempts.

## Configuration

| Property | Default | Meaning |
|---|---|---|
| `aether.spring-ai.chat.options.model` | *(none)* | Route alias for calls that name no model |
| `aether.spring-ai.chat.options.temperature` | *(none)* | Default temperature |
| `aether.spring-ai.chat.options.top-p` | *(none)* | Default nucleus sampling |
| `aether.spring-ai.chat.options.top-k` | *(none)* | Default top-k |
| `aether.spring-ai.chat.options.max-tokens` | *(none)* | Default output token limit |
| `aether.spring-ai.chat.options.stop-sequences` | *(none)* | Default stop sequences, comma-separated |
| `aether.spring-ai.chat.options.seed` | *(none)* | Default seed |
| `aether.spring-ai.chat.options.frequency-penalty` | *(none)* | Default frequency penalty, -2 to 2 |
| `aether.spring-ai.chat.options.presence-penalty` | *(none)* | Default presence penalty, -2 to 2 |
| `aether.spring-ai.chat.options.parallel-tool-calls` | *(none)* | `false` asks for at most one tool call per answer |
| `aether.spring-ai.chat.options.strict-parameters` | *(none)* | `true` refuses a call rather than have a provider ignore one of its options or change its value |
| `aether.spring-ai.embedding.options.model` | *(none)* | Route alias for embedding requests that name no model |
| `aether.spring-ai.embedding.options.dimensions` | *(none)* | Default embedding size; also what `dimensions()` returns |
| `spring.ai.model.chat` | *(unset)* | Spring AI's own selector between chat models. Unset or `aether` keeps `AetherChatModel`; any other value turns it off |
| `spring.ai.model.embedding` | *(unset)* | Spring AI's own selector between embedding models. Unset or `aether` keeps `AetherEmbeddingModel`; any other value turns it off |

An option with no default is not sent, and the provider's own default applies.

The auto-configuration registers `AetherChatModel` and `AetherEmbeddingModel` when Spring AI is on the classpath and the starter's `ChatCompletionUseCase`, `ChatStreamUseCase` and `EmbeddingUseCase` beans exist. Define a bean of either type to replace it:

```java
@Bean
AetherChatModel chatModel(ChatCompletionUseCase chat, ChatStreamUseCase stream) {
    return AetherChatModel.builder()
            .chat(chat)
            .stream(stream)
            .defaultOptions(AetherChatOptions.builder().model("support").temperature(0.2).build())
            .build();
}
```

If the application also has a Spring AI provider starter, there are two `ChatModel` beans and `ChatClient.Builder` cannot choose. Set `spring.ai.model.chat` to pick one, or build each `ChatClient` from the model you mean.

## Observability

Both models report Spring AI's `gen_ai.client.operation` observation to the application's `ObservationRegistry`, with `gen_ai.system` set to `aether` and `gen_ai.request.model` set to the route, so Spring AI's metrics and traces include these calls. The provider that answered is in the response metadata rather than in the observation. Build a model yourself with `.observationRegistry(registry)` to choose the registry; with none, nothing is recorded.

## Testing

The models need only the three use-case ports, and the [TestKit](testkit.md)'s gateway implements all of them, so a test can run the real router on scripted providers without the starter:

```java
MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable());
MockLlm fallback = MockLlm.named("fallback").alwaysReplies("Refunds take five days");
AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);

ChatModel model = AetherChatModel.builder()
        .chat(gateway)
        .stream(gateway)
        .defaultOptions(AetherChatOptions.builder().model("support").build())
        .build();

assertThat(ChatClient.create(model).prompt().user("How long do refunds take?").call().content())
        .isEqualTo("Refunds take five days");
assertThatAether(gateway).failedOverFrom("primary").to("fallback");
```

The same gateway can answer from a [cassette](testkit.md#record-and-replay), a recording of what real providers returned, replayed offline. Put the cassette's provider where the `MockLlm` was and build the model as above:

```java
CassetteSession session = CassetteSession.builder()
        .store(CassetteStore.directory(Path.of("src/test/resources/aether-cassettes")))
        .name("support/refunds")
        .open();
AetherTestGateway gateway = AetherTestGateway.of(session.provider("primary"));
```

A prompt that was not recorded fails the test with a `CassetteMismatchError` naming the fields that differ. With JUnit, `@AetherReplay` on the test class opens the session and passes the gateway in as a parameter.

In a Spring Boot test, declare the gateway as a bean in place of the starter, or keep the starter and register a [`ProviderAdapterFactory`](../spring-boot-starter.md#custom-provider-types) bean that returns a `MockLlm` for a provider type named in the test's `routing.yaml`. A test slice that does this for you is planned ([#176](https://github.com/Ashish-CodeJourney/aether-gateway/issues/176)).

## What it does not carry

Nothing is dropped silently. Content that cannot be sent is refused with an `IllegalArgumentException` before any provider is called; an option the provider has no equivalent for is [named in the metadata](#options), or refused when the call is strict.

**Refused**

- Media that is neither an image nor a PDF (audio, video, other files).
- Media on an `AssistantMessage`.
- A call with no model.

**Not available through Spring AI's model**

- Provider reasoning ("thinking") settings and reasoning blocks. Call `ChatCompletionUseCase` directly for those; the starter's beans stay available next to the `ChatModel`.
- Prompt cache markers. Cache read and write token counts are reported in the usage.
- Message metadata and the name on a tool response. They are Spring AI's own and are not sent.
- The model name on a streamed response.
- Partial tool calls while streaming. Tool calls are emitted whole.
- Image, audio, moderation and speech models. Only `ChatModel` and `EmbeddingModel` are provided.

**Not applied**

- The cache, quotas, guardrails and cost tracking that the gateway composes in its HTTP layer, exactly as for the [starter](../spring-boot-starter.md#what-this-first-version-does-not-do)'s own beans.
- A Spring test slice that swaps the providers under the `ChatModel` for scripted ones is planned ([#176](https://github.com/Ashish-CodeJourney/aether-gateway/issues/176)); until then, see [Testing](#testing).

The decisions behind this page are in [ADR-037](../adr/037-spring-ai-chat-model-on-aether-routing.md).
