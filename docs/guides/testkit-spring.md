---
title: TestKit in Spring tests
description: "Test a Spring Boot application's LLM calls with one annotation: scripted providers behind your own routing file, or recorded Spring AI ChatModel calls replayed with no key and no network."
sidebar:
  order: 14
  badge:
    text: Experimental
    variant: caution
---

`aether-testkit-spring` tests the part of a Spring Boot application that talks to an LLM, with no network, no API key and no running gateway. It has two annotations, and which one you need depends on how your application calls models:

| Your application | Use | What it gives you |
|---|---|---|
| uses [`aether-spring-boot-starter`](../spring-boot-starter.md) (with or without [`aether-spring-ai`](spring-ai.md)) | [`@AetherSpringTest`](#an-application-on-aethers-starter) | A scripted provider behind every provider in **your own routing file**. Script answers, outages, rate limits and timeouts, and see your real failover order run |
| uses Spring AI with any provider, and not Aether | [`@SpringAiCassettes`](#a-spring-ai-application-without-aether) | Its `ChatModel` calls recorded once from the real provider, then replayed |

[Experimental](feature-status.md#experimental) · New and not yet released. The API may change in a minor release.

## Add it

```kotlin
testImplementation("io.github.ashish-codejourney:aether-testkit-spring:<version>")
```

```xml
<dependency>
  <groupId>io.github.ashish-codejourney</groupId>
  <artifactId>aether-testkit-spring</artifactId>
  <version>${aether.version}</version>
  <scope>test</scope>
</dependency>
```

It brings the [TestKit](testkit.md) with it. It does not bring Spring Boot, Spring AI, JUnit, AssertJ or Aether's starter: it uses the ones your application has. It needs Java 21, Spring Boot 4.1, JUnit 6 and `spring-boot-starter-test`, and Spring AI 2.0 for `@SpringAiCassettes`.

## An application on Aether's starter

Say `routing.yaml` sends the alias `support` to a provider named `primary` and then to one named `fallback`, and `SupportAssistant` is your bean that asks the model. This test takes the primary down:

```java
import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.spring.AetherSpringTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@AetherSpringTest
class SupportAssistantTest {

    @Autowired SupportAssistant assistant;

    @Test
    void answersFromTheFallback(AetherTestGateway gateway, @AetherMock("primary") MockLlm primary, @AetherMock("fallback") MockLlm fallback) {
        primary.alwaysFails(Failure.serviceUnavailable());
        fallback.alwaysReplies("We open at 9am.");

        assertThat(assistant.answer("When do you open?")).isEqualTo("We open at 9am.");
        assertThatAether(gateway).failedOverFrom("primary").to("fallback");
    }
}
```

There is no routing to copy into the test. The slice reads the file `aether.routing.location` names, keeps its aliases, chains and model names, and takes retries, circuit breaker, bulkhead, timeouts and prices from your configuration. Only the providers are replaced, whatever their `type` is. Their keys are not needed and their hosts are not looked up, so the routing file of a production profile can be tested as it is: add `@ActiveProfiles("...")`.

### What a test can take

| Type | As | What it is |
|---|---|---|
| `@AetherMock("name") MockLlm` | parameter or instance field | The mock behind the provider of that name in the routing file. A name that is not there fails the test with the names that are |
| `AetherTestGateway` | parameter or instance field | The router your application's calls went through: the call log, attempts, tokens and cost, for `assertThatAether(gateway)` |
| `VirtualClock` | parameter | The clock timeouts and open circuits are measured on. `clock.advance(Duration.ofMinutes(1))` takes no time |
| `CassetteSession` | parameter | The test's [cassette](#replay-instead-of-scripts), if it has one |

Parameters work in test, `@BeforeEach` and `@AfterEach` methods. Everything you can script on a `MockLlm` is in the [TestKit guide](testkit.md); the usual outages are:

```java
primary.alwaysFails(Failure.rateLimited());                      // 429
primary.alwaysFails(Failure.timeout(Duration.ofSeconds(30)));    // on the virtual clock: the test does not wait
primary.alwaysFails(Failure.connectionReset());
```

### What is new for each test

The application context is shared, as in any Spring test, but every test starts with unscripted mocks, an empty call log, closed circuits, free bulkheads and a new clock. `@DirtiesContext` and reset methods are not needed.

A request that no script matches fails the test, also when your application caught the error and answered with an apology.

These keep their state between tests, because they are your application's own beans: a `CircuitBreakerRegistry`, cache, quota or request log you inject yourself. The router under test does not use them.

### Test slices and Spring AI

`@AetherSpringTest` also works on `@WebMvcTest`, `@JsonTest` and other slices, and brings the starter's beans into them. With `aether-spring-ai` on the classpath, `ChatClient` and the `ChatModel` go through the same mocks.

### Replay instead of scripts

A mock answers what you thought a model would say. A cassette holds what one did say. Put `@AetherCassette` on the class or the method and the providers answer from a recording:

```java
import com.aether.gateway.testkit.spring.AetherCassette;

@Test
@AetherCassette("support/opening-hours")
void answersAsTheModelDid() {
    assertThat(assistant.answer("When do you open?")).contains("9");
}
```

[Record it once](#record-and-replay) with your real keys set. A recording run calls the providers your application would call, with the adapters and keys the starter builds from the routing file; there is nothing to configure for it. If a provider the test needed has no key, no cassette is written and the test says which one. A test uses scripts or a cassette, not both.

## A Spring AI application without Aether

The application needs no change and no routing file. The test looks like any other, with one more annotation:

```java
import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.testkit.spring.SpringAiCassettes;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@SpringAiCassettes
class OrderAssistantTest {

    @Autowired OrderAssistant assistant;   // uses ChatClient, with tools

    @Test
    void cancelsAnOrder() {
        assertThat(assistant.ask("Cancel order 42")).contains("cancelled");
    }
}
```

Run it once with `AETHER_TESTKIT_MODE=record` and the provider's key, commit the file it writes, and from then on it runs with neither. Calls, streams and tool calls are recorded. Your tools really run, in both modes: only the model's side comes from the cassette.

While replaying, every `spring.ai.*.api-key` property has a stand-in value, so the application starts without a key and holds none on a machine that has one. A provider that needs something else to start, such as a region or a project id, still needs it: give it any value in the test's properties.

Inject the interface `ChatModel` or a `ChatClient`, not a provider's class such as `OpenAiChatModel`. The recorded model stands in front of the provider's, and Spring reports a bean of the wrong type otherwise.

## Record and replay

1. **Record.** Set the provider's key and run the one test in record mode:

   ```bash
   # Maven
   mvn test -Dtest=OrderAssistantTest -Daether.testkit.mode=record

   # Gradle passes the environment on to tests, not -D properties
   AETHER_TESTKIT_MODE=record ./gradlew test --tests OrderAssistantTest --rerun
   ```

   This calls the real provider, and costs what those calls cost. If the test passes, it writes `src/test/resources/aether-cassettes/OrderAssistantTest/cancelsAnOrder.json`.
2. **Read the file, then commit it.** It holds the prompts and the answers in plain JSON.
3. **Replay.** Every other run. This is the default; nothing is ever recorded unless you ask, and with the `CI` environment variable set recording is refused.
4. **Record again** when you change a prompt, a tool or the model. The failing test shows the difference.

Set the mode with the property or the variable, not in `junit-platform.properties`: Spring needs to know it before JUnit's settings reach it.

`@AetherCassette` is optional with `@SpringAiCassettes`. Its attributes, on a class or a method:

| Attribute | Default | |
|---|---|---|
| `value` | the class's and method's name | The cassette's name on a method; the directory of its tests' cassettes on a class |
| `dir` | `src/test/resources/aether-cassettes` | Where cassettes are kept. `aether.testkit.cassettes.dir` changes it for a whole run |
| `mode` | `REPLAY` | What to do when the command line says nothing. Leave it alone in code you commit |
| `ignore` | none | Request fields left out of matching: `{"temperature", "messages[0].content"}` |
| `matchProvider` | `false` | Also match the provider's name, or the name of the `ChatModel` bean |
| `excludeFields` | none | Fields never written to the cassette: `{"response.id"}` |

### What is recorded

| | Recorded and compared | Not recorded |
|---|---|---|
| Request | Model, messages, images and documents, tool definitions, temperature, max tokens, stop sequences, top-p, top-k, penalties, output schema | Options only one provider has, message metadata. Two requests that differ only in these are the same to a cassette |
| Answer | Text, tool calls, finish reason, token usage, id, model name (not for a Spring AI stream) | HTTP headers. For Spring AI also: reasoning, media in an answer, provider metadata |
| Failures | `@AetherSpringTest`: yes, and replayed | `@SpringAiCassettes`: no, because the provider's own exception could not be thrown again. A test in which a live call failed writes no cassette |
| Other models | Embeddings through Aether's starter | Spring AI embedding, image and audio models: they are left as they are and would call their provider |

So that both runs see the same thing, a recording run already gives your application the answer in the recorded form, without the parts in the last column.

### Keys in cassettes

Headers are never recorded. In text, the recorder masks the value of every property and environment variable whose name says it is a credential (`...api-key`, `...password`, `...token`, `...secret`), wherever it turns up: in a prompt, a tool's arguments or result, or an answer, also when a stream splits it. Everything the [TestKit masks](testkit.md#record-and-replay) by its shape is masked too. It cannot know that a customer's address is confidential, so read a new cassette before you commit it.

## Shared contexts and parallel tests

Spring starts one application context for all test classes with the same configuration. These annotations keep that working:

- **`@AetherSpringTest` classes share a context** when everything else Spring compares is the same: configuration classes, active profiles, properties, bean overrides, and slice annotations such as `@AutoConfigureMockMvc`. Which mocks you use and `@AetherCassette` make no difference.
- **`@SpringAiCassettes` classes share one too**, in a replay run. A class with `mode = RECORD` in its annotation gets a context of its own, because that one needs the real key.
- **A class with one of these annotations and a class without never share one.**

JUnit's [parallel execution](https://docs.junit.org/current/user-guide/#writing-tests-parallel-execution) is safe without any setting. Tests on different contexts run at the same time. Tests on the same context take turns, since they use the same beans and could not tell their calls apart. The methods of one class, and the `@Nested` classes inside an annotated class, run one after the other. If an LLM test suite must run faster in parallel, test the assistant without Spring, with [`@AetherTest`](testkit.md), where every test has its own gateway.

Calls your application makes on other threads belong to the test that is running. Wait for them before the test ends.

## Troubleshooting

| Message or symptom | What to do |
|---|---|
| `No cassette "OrderAssistantTest/cancelsAnOrder"` | The test has not been recorded. Run it in [record mode](#record-and-replay) and commit the file |
| A `CassetteMismatchError`, or `A request matched no recording in the cassette, and the test did not fail on it` | The application now asks something else than when it was recorded. The message lists what was asked and what is recorded. Record again, or `ignore` a field that changes on every run, such as a date in the system prompt |
| `The cassette was not written: a live model call failed` | The provider refused or was not reachable; its error follows. `This context was started to replay` means the mode was set in a place Spring cannot see: use the system property or the environment variable |
| `The cassette was not written: provider "..." has no credentials on this machine` | Set the variable `apiKeyEnvVar` names in the routing file |
| `A MockLlm received a request that no scripted rule matches` | Script the mock for that provider. Often it is the fallback, reached because the primary failed |
| `The application called Aether's router` or `a chat model` outside a test | Something calls a model while the application starts, or after the test ended. Nothing can answer it then |
| `Two tests run on the same application context at the same time` | Two JUnit runs in one JVM share Spring's contexts. Start all tests in one run |
| A placeholder in the routing file has no value | The slice reads the file as your application does. Set the variable's name as a test property: `@SpringBootTest(properties = "SUPPORT_ROUTE=...")` |
| `NoSuchBeanDefinitionException` or a type mismatch for `OpenAiChatModel` and the like | Inject `ChatModel` |

## Not there yet

- Recorded [timings](testkit.md#record-and-replay) are not replayed in Spring tests.
- The wait between retries is not simulated on the virtual clock.
- Spring AI embedding, image and audio models are not recorded.
- The cache, quotas and guardrails of the gateway server are not part of the starter, and so not of these tests.

The [support assistant sample](../../examples/support-assistant/README.md) is a complete application tested this way. The decisions behind this page are in [ADR-044](../adr/044-testkit-in-spring-tests.md).
