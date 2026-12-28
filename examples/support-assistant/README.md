# Support assistant: a sample Spring Boot application

A small customer-support service that answers questions with an LLM through Aether's in-process router. It uses the [Spring Boot starter](../../docs/spring-boot-starter.md) in the application and the [TestKit](../../docs/guides/testkit.md) in its tests, and it runs with no provider key.

It is a separate Gradle build that takes both libraries by their Maven coordinates, the way your own application would. Copy the directory to start from it.

## What it shows

| | Where |
|---|---|
| A primary and a fallback provider behind one route alias | `src/main/resources/routing.yaml` |
| Asking the model through the starter's `ChatCompletionUseCase` | `SupportAssistant.answer` |
| A tool the model can call (order lookup), with the tool loop in the application | `OrderLookupTool`, `SupportAssistant.converse` |
| Streaming, tool calls included, over server-sent events | `SupportAssistant.stream`, `StreamedReply`, `SupportController` |
| Which provider and model served each answer, its token usage and estimated cost | `SupportAssistant.complete`, `StreamedReply.read`, `SupportAnswer` |
| Logging every attempt that failed, with an observer | `AttemptLog` |
| Tests on scripted providers: failover, rate limits, timeouts, tool calls, streams | `src/test/java` |

The sample does not use Spring AI yet: it calls the starter's use cases directly and runs the tool loop itself. For `ChatClient` on the same router, see the optional [`aether-spring-ai`](../../docs/guides/spring-ai.md) module.

## Requirements

- Java 21 or newer. The build uses a Java 21 toolchain and Gradle downloads one if none is installed.
- Spring Boot 4.1 (set in `build.gradle.kts`).
- The Aether libraries in a version that runs on Java 21 and includes the TestKit. **No released version does yet:** releases up to 1.6.0 were compiled for Java 25, and `aether-testkit` is first published with the release after 1.6.0. Until then, build them from this repository:

  ```bash
  (cd ../../aether-gateway && ./gradlew publishToMavenLocal)   # publishes version 0.0.0-SNAPSHOT to ~/.m2
  ```

  That build uses a Java 25 toolchain, which Gradle downloads if it is not installed; the jars it publishes are Java 21 bytecode. `gradle.properties` holds the version (`aetherVersion=0.0.0-SNAPSHOT`). Once a later release is on Maven Central, set it to that version and skip the step above. The build looks in the local Maven repository only for the `io.github.ashish-codejourney` group.

## Run it

```bash
./gradlew bootRun
```

No key and no network are needed: both providers in `routing.yaml` are Aether's built-in `echo` provider, which answers `Echo: ` followed by the question.

```console
$ curl -s localhost:8080/support/answers -H 'Content-Type: application/json' \
    -d '{"question":"Where is my order A-1001?"}'
{"answer":"Echo: Where is my order A-1001?","provider":"primary","model":"gpt-5-mini","llmCalls":1,"toolsUsed":[],"usage":{"promptTokens":71,"completionTokens":7,"totalTokens":78},"estimatedCostUsd":0.00003175}

$ curl -sN localhost:8080/support/answers/stream -H 'Content-Type: application/json' \
    -d '{"question":"Where is my order A-1001?"}'
event:delta
data:{"text":"Echo: "}

event:delta
data:{"text":"Where "}

...

event:summary
data:{"answer":"Echo: Where is my order A-1001?","provider":"primary","model":"gpt-5-mini","llmCalls":1,"toolsUsed":[],"usage":{"promptTokens":71,"completionTokens":7,"totalTokens":78},"estimatedCostUsd":0.00003175}
```

The application also logs one line per answer:

```text
Answered by primary/gpt-5-mini in 1 model call(s), tools []: 71 prompt + 7 completion tokens, estimated cost 0.00003175 USD
```

The echo provider never calls a tool, so the order lookup only happens with a real model or in the tests. It ignores the model name too: `routing.yaml` names `gpt-5-mini` only so that the answers are priced, at that model's list price.

### The API

| Request | Answer |
|---|---|
| `POST /support/answers` with `{"question": "..."}` | `200` with the answer, the provider and model that wrote it, `llmCalls` (one, plus one per round of tool calls), `toolsUsed`, `usage` summed over those calls and `estimatedCostUsd` (`null` when a model used has no price) |
| `POST /support/answers/stream`, same body | `200 text/event-stream`: a `delta` event per piece of text, then one `summary` event with the body above, or one `error` event. Text a model writes before it calls a tool is streamed too; `answer` in the summary is the final text only |
| Every provider failed, or the model kept asking for tools | `503` problem JSON with a `code`; on the stream, the `error` event |
| A blank question | `400` problem JSON |

Order ids the in-memory repository knows: `A-1001` (shipped), `A-1002` (processing), `A-1003` (delivered).

## Watch a failover, still without a key

```bash
./gradlew bootRun --args='--spring.profiles.active=outage'
```

The `outage` profile loads `routing-outage.yaml`: the primary is an OpenAI-compatible provider on a local port where nothing listens, and the fallback is the echo provider. Every answer now says `"provider":"fallback"`, and the log shows why:

```text
WARN  AttemptLog       : Attempt 1 on primary/unreachable-model failed_over: provider_unreachable
WARN  AttemptLog       : Attempt 2 on primary/unreachable-model failed_over: provider_unreachable
INFO  SupportAssistant : Answered by fallback/gpt-5-mini in 1 model call(s), tools []: ...
```

The router tries a failing provider twice before moving on (once, if it timed out). After three failures the primary's circuit opens and it is skipped without a call (`circuit_open`) for five seconds.

## Real providers

The `providers` profile loads `routing-providers.yaml`: three providers and three routes, one starting at each. No provider is the default; `SUPPORT_ROUTE` picks the route and the application does not start without it.

| `SUPPORT_ROUTE` | Chain |
|---|---|
| `anthropic-first` | Anthropic, then Ollama, then the OpenAI-compatible provider |
| `ollama-first` | Ollama, then the OpenAI-compatible provider, then Anthropic |
| `openai-compatible-first` | the OpenAI-compatible provider, then Anthropic, then Ollama |

| Provider | Needs | Model in the file |
|---|---|---|
| `anthropic` | `ANTHROPIC_API_KEY` | `claude-haiku-5-5` |
| `ollama` | Ollama on `http://localhost:11434` with the model pulled (`ollama pull llama3.2`); no key | `llama3.2` |
| `openai-compatible` | `OPENAI_API_KEY`; the base URL in the file is OpenAI's | `gpt-4.1-mini` |

```bash
export ANTHROPIC_API_KEY=...     # the keys of the providers you have
export OPENAI_API_KEY=...
SUPPORT_ROUTE=ollama-first ./gradlew bootRun --args='--spring.profiles.active=providers'
```

Things to know:

- **A provider with no key still loads, and is passed over.** The startup log has one `WARN` per provider whose key variable is unset, naming the variable. When the router reaches that provider it does not call it and tries the next one in the chain, so `anthropic-first` without `ANTHROPIC_API_KEY` is served by Ollama. To refuse to start instead, set `aether.routing.fail-on-missing-credentials=true`. A key that is set but wrong is different: the provider answers 401, and a 4xx ends the chain.
- **The local Ollama address has to be allowed.** Aether refuses a provider on a loopback or private address unless its host is listed; `application-providers.yml` lists `localhost` in `aether.security.allowed-provider-hosts`. See [self-hosted models](../../docs/guides/providers.md#self-hosted-models-ollama-vllm-and-others).
- **Addresses and models come from the environment.** `routing-providers.yaml` uses `${NAME:default}` placeholders, so another OpenAI-compatible endpoint (vLLM, LiteLLM, a hosted one), other models or a remote Ollama need no edit: set `SUPPORT_OPENAI_COMPATIBLE_URL`, `SUPPORT_OLLAMA_URL` (and `SUPPORT_ALLOWED_PROVIDER_HOSTS` if it is on a private address), `SUPPORT_ANTHROPIC_MODEL`, `SUPPORT_OLLAMA_MODEL` or `SUPPORT_OPENAI_COMPATIBLE_MODEL`. A key cannot come from a placeholder; `apiKeyEnvVar` names its variable. For anything else, point `aether.routing.location` at your own file (`file:/etc/support/routing.yaml`).
- **Starting does not need DNS.** A provider whose host does not resolve is kept with a warning and passed over until it does; a host that resolves to a private address still stops the application unless it is allow-listed.
- **Prices are built in.** The starter carries the gateway's own price list, which has the Anthropic and OpenAI models above. A model it does not have, such as `llama3.2` on your own machine, has no estimated cost (`null`, not zero). To price it, or to replace a list price with your own rate, point `aether.cost-model.location` at a file with just those entries ([how](../../docs/spring-boot-starter.md#what-an-answer-cost)).
- With a real model, ask about an order to see the tool call: the answer comes back with `"llmCalls":2,"toolsUsed":["lookup_order"]`.

None of the three is exercised by this repository's CI, which has no keys: the profile is only loaded, never called.

## The tests

```bash
./gradlew test
```

40 tests, no network and no key.

| Test class | How it is wired | What it covers |
|---|---|---|
| `SupportAssistantTest` | `@AetherTest`: the production router in-process on two `MockLlm` providers, no Spring | a scripted answer; failover on 503 and on 500; a rate limit retried on the same provider; the tool-call round trip and what goes back to the model; an unknown order; unusable tool arguments; the tool-loop limit; a timeout on the virtual clock; every provider down; cost with and without a price, priced by the routed model and not by the name the provider reports |
| `SupportAssistantStreamingTest` | the same | the answer piece by piece; a tool call in a stream, also when its arguments arrive in fragments; failover before the first piece; a stream that breaks part way; a listener that fails (the provider call is cancelled); a stream that goes silent |
| `UnscriptedQuestionTest` | a gateway built by hand | a request no rule matches fails with the request and the scripted rules in the message |
| `SupportApiTest` | `@SpringBootTest` and MockMvc, the starter's own router, a `MockLlm` behind every provider of `routing.yaml` | both endpoints over HTTP, the JSON and event-stream bodies, failover through the application's routing file, 503, 400 and an unknown cost written as `null` |
| `SupportApiOnTestGatewayTest` | `@SpringBootTest` and MockMvc, an `AetherTestGateway` bean in place of the starter's router | failover and streaming over HTTP on routes built in the test; `routing.yaml` is not read |
| `KeylessProfilesTest` | `@SpringBootTest`, nothing replaced | the default and `outage` profiles answer with the echo provider |
| `ProvidersProfileTest` | starts the `providers` profile for each route | the real-provider routing file loads, and its hosted models have a price; no provider is called |

Three things in them are worth copying:

- **`Assistants.assistantOn(gateway)`**: the assistant depends on the `ChatCompletionUseCase` and `ChatStreamUseCase` ports, and `AetherTestGateway` implements both, so a plain unit test hands it the test gateway and gets the real failover, retries, circuit breakers and timeout budget.
- **`MockProviders`**: until Aether has a Spring test slice ([#176](https://github.com/Ashish-CodeJourney/aether-gateway/issues/176)), this `@TestConfiguration` is the way to keep the application's own `routing.yaml` and the starter's router in a Spring test while replacing only the provider calls. The starter's circuit breakers live as long as the context, so `SupportApiTest` starts a fresh one for every test (`@DirtiesContext`).
- **An `AetherTestGateway` bean**: declared in a `@TestConfiguration`, it replaces the starter's three use cases with no `@Primary`, because each of the starter's beans backs off for an application bean of its type. Use it when the routes can be built in the test; use `MockProviders` when the test should run on the application's own routing file.

The timeout test scripts a four second timeout. A provider that times out is not tried again, so the virtual clock moves on four seconds before the fallback answers, and the test itself takes milliseconds. The gateway's own [limits](https://ashish-codejourney.github.io/aether-gateway/docs/guides/routing/#timeouts) (five minutes for one attempt, ten for the whole request) are far from being reached.

## Rough edges

This sample was written from the public guides alone, to find what a new user trips over. What it found is tracked here, with the workaround the sample uses:

| Issue | Workaround in the sample |
|---|---|
| [#196](https://github.com/Ashish-CodeJourney/aether-gateway/issues/196) A provider with no `baseUrl` failed with a `NullPointerException` at startup | fixed in the release after 1.6.0: `anthropic` and `openai` default to their vendor's endpoint, and a type that needs a `baseUrl` says so by name. The providers in `routing-providers.yaml` keep theirs |
| [#197](https://github.com/Ashish-CodeJourney/aether-gateway/issues/197) `routing.yaml` took no `${...}` placeholders | fixed in the release after 1.6.0: `routing-providers.yaml` takes its base URLs and models from variables with defaults. A placeholder cannot expand a credential. The order of a chain is still not a placeholder, hence one route per starting provider |
| [#198](https://github.com/Ashish-CodeJourney/aether-gateway/issues/198) An unset key variable was silent at startup and ended the chain with a 401 | fixed in the release after 1.6.0: a warning at startup, and the provider is passed over (see above) |
| [#199](https://github.com/Ashish-CodeJourney/aether-gateway/issues/199) A provider host that did not resolve stopped the application from starting | fixed in the release after 1.6.0: the application starts, warns and does not call that provider until its host resolves and passes the address check. `ProvidersProfileTest` no longer skips itself without DNS |
| [#201](https://github.com/Ashish-CodeJourney/aether-gateway/issues/201) Retries, the timeout budget and the circuit breaker are fixed and undocumented | `@DirtiesContext`. The timeout limits are settings now (`aether.routing.timeouts.*` and `timeouts:` in `routing.yaml`); retries and the circuit breaker are still fixed |
| [#202](https://github.com/Ashish-CodeJourney/aether-gateway/issues/202) No request builder, no stream collector, no guide for tools and streaming | `SupportAssistant.request`, `StreamedReply` |
| [#203](https://github.com/Ashish-CodeJourney/aether-gateway/issues/203) TestKit gaps: timeout budget default, `@AetherTest` options, expected unmatched requests | `UnscriptedQuestionTest` builds its gateway by hand |

The gateway bounds every provider call itself ([timeouts](https://ashish-codejourney.github.io/aether-gateway/docs/guides/routing/#timeouts): five minutes for an answer or a stream's first piece, two minutes of silence in a stream, ten minutes for a request, all configurable). `support.assistant.stream-timeout` is the application's own limit on a whole streamed reply, which the gateway does not have.

## What it is not

- Not a conversation: each request is one question, with no history.
- No authentication, rate limiting or persistence. Orders are three records in memory.
- No response cache or quota. The starter provides `CachePort` and `QuotaPort` beans but does not apply them to calls; the sample does not either.
- No Spring AI. The starter exposes Aether's own ports; a Spring AI `ChatModel` on top of them is [#191](https://github.com/Ashish-CodeJourney/aether-gateway/issues/191).

## In CI

The `Sample application` workflow (`.github/workflows/sample-app.yml`) publishes the libraries of the commit to the runner's local Maven repository, then, on Java 21 only, builds and tests this sample against them, starts the boot jar and calls both endpoints on the default and `outage` profiles (`.github/scripts/sample-app-smoke.sh`).
