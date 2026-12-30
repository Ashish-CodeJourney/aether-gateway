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

It is first published with the release after 1.6.0; until then, build it with `./gradlew publishToMavenLocal` in `aether-gateway/`, and use the same version for the starter. The [quickstart](testkit-quickstart.md) goes from here to a first failover test.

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

:::caution[A host name is not checked for where it leads]
In production the starter looks up each provider's host and refuses one that leads to a private address, unless `aether.security.allowed-provider-hosts` allows it. A test does not look it up. So a routing file can pass its tests and be refused in production. An address written as a number is checked in both.
:::

Aether calls no provider in such a test, whichever way your application takes to it. A bean that asks `RoutingPolicyRepository` for a provider's adapter and calls it past the router gets the error `No provider is called under @AetherSpringTest`. An application that defines an `AetherRouter` bean of its own cannot be tested this way, and its context does not start; beans that wrap the `AetherRouter` or the use cases they are given are fine. A [recording run](#record-and-replay) does call the providers.

:::caution[Only calls through Aether are answered]
- **A Spring AI model of your own**, such as the `OpenAiChatModel` of a Spring AI starter, calls its provider past Aether. A context with a `ChatModel` or `EmbeddingModel` that is not Aether's does not start, in a recording run either, and the message names the bean. Leave it out with `spring.ai.model.chat=none` or `spring.ai.model.embedding=none`. If the test mocks it, or it wraps Aether's, allow it: `@AetherSpringTest(allowOwnSpringAiModels = true)`.
- **That check looks at the beans Spring knows as such models.** It does not see a bean or a factory whose declared type is `Object` or says nothing, unless Spring has created it by then, a bean registered after the context has started, a model your code creates with `new`, a call made while the application starts, or an image or audio model.
- **Any other HTTP client** in your application is not seen. It reaches the network as in production: point its address at a local stub.
- **In a recording run** calls that bypass Aether's router, by an allowed model of your own or another client, reach the real provider and are not in the cassette. The replay will not answer them.
:::

### What a test can take

| Type | As | What it is |
|---|---|---|
| `@AetherMock("name") MockLlm` | parameter or instance field | The mock behind the provider of that name in the routing file. A name that is not there fails the test with the names that are |
| `AetherTestGateway` | parameter or instance field | The router your application's calls went through: the call log, attempts, tokens and cost, for `assertThatAether(gateway)` |
| `VirtualClock` | parameter | The clock timeouts and open circuits are measured on. `clock.advance(Duration.ofMinutes(1))` takes no time |
| `CassetteSession` | parameter | The test's [cassette](#replay-instead-of-scripts), if it has one |

Parameters work in test, `@BeforeEach` and `@AfterEach` methods. Everything you can script on a `MockLlm` is in the [TestKit guide](testkit.md); the usual outages are:

```java
import com.aether.gateway.testkit.Failure;
import java.time.Duration;

primary.alwaysFails(Failure.rateLimited());                      // 429
primary.alwaysFails(Failure.timeout(Duration.ofSeconds(30)));    // on the virtual clock: the test does not wait
primary.alwaysFails(Failure.connectionReset());
```

### What is new for each test

The application context is shared, as in any Spring test, but every test starts with unscripted mocks, an empty call log, closed circuits, free bulkheads and a new clock. `@DirtiesContext` and reset methods are not needed: `AetherRouter.forgetFailures()` still works, on the gateway of the running test.

A request that no script matches fails the test, also when your application caught the error and answered with an apology. A test that sends one on purpose calls `gateway.expectUnmatchedRequests()`, and then fails if none came.

These keep their state between tests, because they are your application's own beans: a `CircuitBreakerRegistry`, cache, quota or request log you inject yourself. The router under test does not use them. A chat memory bean keeps conversations between tests too: clear it for each test when recording, or [an answer from another test](#keys-and-personal-data-in-cassettes) stops the recording.

### Test slices and Spring AI

`@AetherSpringTest` also works on `@WebMvcTest`, `@JsonTest` and other slices, and brings the starter's beans into them. With `aether-spring-ai` on the classpath, `ChatClient` and the `ChatModel` go through the same mocks.

### Replay instead of scripts

A mock answers what you thought a model would say. A cassette holds what one did say. Put `@AetherCassette` on the class or the method and the providers answer from a recording:

```java
import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.testkit.spring.AetherCassette;
import org.junit.jupiter.api.Test;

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
3. **Replay.** Every other run. This is the default; nothing is ever recorded unless you ask, and on a CI service recording is refused. One is recognised by `CI`, `GITHUB_ACTIONS`, `GITLAB_CI`, `JENKINS_URL`, `TF_BUILD`, `BUILDKITE`, `CIRCLECI` or `TEAMCITY_VERSION` in the environment.
4. **Record again** when you change a prompt, a tool or the model. The failing test shows the difference.

A recording can fail when your application sends an earlier answer back in which a value was masked: see [When a recording is refused](#when-a-recording-is-refused).

Set the mode with the property or the variable, not in `junit-platform.properties`: Spring needs to know it before JUnit's settings reach it.

`@AetherCassette` is optional with `@SpringAiCassettes`. Its attributes, on a class or a method:

| Attribute | Default | |
|---|---|---|
| `value` | the class's and method's name | The cassette's name on a method; the directory of its tests' cassettes on a class. Each invocation of a repeated or parameterized test adds its number, also to a name you give: `colours-1`, `colours-2` |
| `dir` | `src/test/resources/aether-cassettes` | Where cassettes are kept. `aether.testkit.cassettes.dir` changes it for a whole run |
| `mode` | `REPLAY` | What to do when the command line says nothing. Leave it alone in code you commit |
| `ignore` | none | Request fields left out of matching: `{"temperature", "messages[0].content"}` |
| `matchProvider` | `false` | Also match the provider's name, or the name of the `ChatModel` bean |
| `excludeFields` | none | Fields never written to the cassette: `{"response.id"}` |
| `notSecret` | none | Settings whose values are not secrets although their names sound like it: `{"cache.key"}`. A key a provider is called with stays masked |
| `alsoSecret` | none | More settings whose values are secrets: `{"crm.pin"}`. A name that is not set stops a recording |
| `alsoSecretValues` | none | Texts that must not be in the cassette, such as the name of a customer: `{"Project Bluebird"}`. Not for real keys, which do not belong in code |
| `maskPersonalData` | `true` | Replace email addresses, phone numbers and the like by placeholders. [Keys are masked regardless](#keys-and-personal-data-in-cassettes) |

### What is recorded

| | Recorded and compared | Not recorded |
|---|---|---|
| Request | Model, messages, images and documents, tool definitions, temperature, max tokens, stop sequences, top-p, top-k, penalties, output schema | Options only one provider has, message metadata. Two requests that differ only in these are the same to a cassette |
| Answer | Text, tool calls, finish reason, token usage, id, model name (not for a Spring AI stream) | HTTP headers. For Spring AI also: reasoning, media in an answer, provider metadata |
| Failures | `@AetherSpringTest`: yes, and replayed | `@SpringAiCassettes`: no, because the provider's own exception could not be thrown again. A test in which a live call failed writes no cassette |
| Other models | Embeddings through Aether's starter | Spring AI embedding, image and audio models: they are left as they are and would call their provider |

A recording run sends the provider what production sends. That includes what only this provider's messages have, such as DeepSeek's reasoning or Gemini's thought signatures, which the model needs back with the result of a tool. Your application gets the answer in the recorded form, without the parts in the last column, so that it does the same when it replays. A streamed answer reaches it when it is complete.

Options are recorded as you set them, also values Aether's own router would refuse, such as `num-predict: -1` for no limit.

:::caution[A cassette does not notice every change]
Only the second column of this table is compared. Two requests replay the same recording when they differ only in

- an option one provider has and others do not, such as a reasoning effort, a thinking budget or a safety setting;
- the reasoning or signatures sent back with an earlier answer, or other message metadata;
- the name of the tool a tool result belongs to, when the result has a call id.

If you change one of these, record again: a passing replay says nothing about it.
:::

### Keys and personal data in cassettes

Headers are never recorded. In text, the recorder masks what your settings say is a secret, and everything the [TestKit masks](testkit.md#what-is-masked) by its shape:

- **By name.** The value of every property and environment variable whose name has `password`, `passwd`, `passphrase`, `secret`, `token`, `api-key`, `credential`, `jwt`, `bearer`, `authorization` or `connection-string` anywhere in it, or `pass`, `pat`, `auth`, `pwd`, `key` or a word that ends in `key` as a word of its own, or `pem` as the last word: `spring.ai.openai.api-key`, `PGPASSWORD`, `SMTP_PASS`, `backup.api-key-2`, `OPENAI_KEY_PROD`. A name that only says something about a credential, such as `token-uri`, `key-serializer` or `max-tokens`, does not count.
- **In an address.** The password in the value of any other setting: `scheme://user:password@host`, `...;password=...`, `...?password=...`, and a token in place of the user, as in `https://token@host`.
- **By use.** Every key the routing file refers to, whatever it is called.

A name can miss, and a name can mislead. A property called `crm.pin` is not recognised, and `cache.key=customer` makes every "customer" in a prompt a `[SECRET_1]`. Say so on the annotation, with the names of settings, or in `alsoSecretValues` with a text that must not be in the file:

```java
import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.testkit.spring.AetherCassette;
import org.junit.jupiter.api.Test;

@Test
@AetherCassette(notSecret = "cache.key", alsoSecret = "crm.pin", alsoSecretValues = "Project Bluebird")
void findsACustomer() {
    assertThat(assistant.ask("Which customer has the PIN 998877?")).isEqualTo("The customer behind [SECRET_2] has it.");
}
```

The cassette lists the names of the settings whose values were masked in it, never the values. If a replay on another machine does not match, the message compares them with the settings masked there.

**What of a secret is found**, in a prompt, a tool's arguments or result, an answer or its metadata, also when a stream splits it:

- the whole value, if it has at least 6 characters. A shorter one would match ordinary words, so it is not masked. Give test systems longer ones, or `excludeFields` the field it is in;
- any run of 12 or more consecutive characters of it within one field, and in the text of a provider's error any run of 6 or more.

Upper and lower case, URL encoding, JSON escapes and Base64 make no difference, and the [TestKit guide](testkit.md#what-is-masked) has the rule in full, with [what it does not find](testkit.md#what-masking-does-not-find). Shorter pieces stay: the last four characters a provider shows of a key can be in a cassette, and so can a numeric secret of fewer than 12 digits where it is a number in JSON, such as `{"orderId":998877}`. If a provider refuses the key, or access with it, during a recording, no cassette is written.

While recording, a failure of a test, `@BeforeEach` or `@AfterEach` method is shown without secrets: in its message and its causes, a run of 6 or more characters of a known secret is replaced. The messages for a request that matches no recording or no script are masked in every run. Not covered: failures that come from another JUnit extension, such as one that collects soft assertions, failures of a test that replays, and what your application logs itself.

**Personal data** becomes placeholders as well, and your application sees them while it records, exactly as it will on replay. If the model calls `findOwner("bob@example.com")`, your tool is given `[EMAIL_1]`; the provider gets its own words back.

A card number or another personal value that is a bare number in JSON, such as `{"card":4111111111111111}`, stays as it is. Written as a string, it is masked.

Two customers' answers can look the same once they are masked, so an earlier answer is never recognised by how it looks. While recording, three rules decide what the model is sent:

1. The very message object your application was given goes back as the model said it.
2. So does a copy that kept the message's metadata and still has the same text and tool calls. A chat memory that stores the metadata makes such copies, and so does Spring AI for a streamed answer.
3. Any other message is sent exactly as your application built it, and nothing is put back. If it holds a placeholder, the recording fails, because nobody can know whose value it was.

A conversation in which nothing was masked is never refused, and replay never is. If your application stops reading a stream early, the provider is later sent the part the application was given, completed to the end of a masked value that had begun.

Only the model's own earlier answers are checked. If your application quotes one in a system or user message, or a tool returns a masked argument it was given, the provider receives the placeholder, `[EMAIL_1]`, as text.

With `@AetherSpringTest`, rule 2 does not apply: a gateway message has no metadata. A `ChatClient` on Aether's own chat model keeps the message object for calls, also in Spring AI's in-memory chat memory, but not for streams.

#### When a recording is refused

The message starts with `This request cannot be recorded: it holds [EMAIL_1] in an earlier answer`, and names the placeholders and the cause.

| Cause | What to do |
|---|---|
| The answer is from another test | Clear the chat memory before each test, and do not keep message objects in static fields |
| The application trimmed the answer, tidied it up or built a new message from it | Send back the message you were given, and change only what you show |
| The chat memory stores only text | Store the metadata too (without Aether), use an in-memory chat memory in the test, or turn the masking off as below |
| The answer was streamed through `AetherChatModel`, or put together with the starter's `StreamCollector` | The complete message is a new object, so it is not known. Call instead of streaming in that test, or turn the masking off |
| Spring AI joined the text streamed before a tool call and the answer after it into one message | Turn the masking off for that test |
| The answer of `AetherChatModel` has thinking, which Spring AI does not send back | Leave it out of the cassette with `excludeFields = "response.choices[*].message.thinking"`, or turn the masking off |
| The placeholder is `[SECRET_1]` | Secrets stay masked, so `maskPersonalData = false` does not help. Send the message object back. If the value is no secret, name its setting in `notSecret` |
| The placeholder is `[REDACTED]` | Take the field out of `excludeFields` |

Turning the masking off means `maskPersonalData = false`, with test data that belongs to nobody.

When a tool must work with the real value, use test data that belongs to nobody and turn the masking off for that test:

```java
import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.testkit.spring.AetherCassette;
import org.junit.jupiter.api.Test;

@Test
@AetherCassette(maskPersonalData = false)
void findsTheOwnerOfAnAddress() {
    assertThat(assistant.ask("Who owns bob@example.com?")).isEqualTo("Nobody: bob@example.com is an example.");
}
```

The recorder cannot know that a customer's name is confidential, so read a new cassette before you commit it.

## Shared contexts and parallel tests

Spring starts one application context for all test classes with the same configuration. These annotations keep that working:

- **`@AetherSpringTest` classes share a context** when everything else Spring compares is the same: configuration classes, active profiles, properties, bean overrides, and slice annotations such as `@AutoConfigureMockMvc`. Which mocks you use and `@AetherCassette` make no difference, except that classes with `allowOwnSpringAiModels = true` share only with their like.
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
| `Cassette "..." was not written: provider "..." refused the key or denied access` | With status 401 the key is wrong. With 403 it may be right and have no access to the model, or the provider's policy or your region forbids the call. Nothing is recorded in either case |
| `The application has Spring AI models that do not go through Aether` | [Leave them out, or allow them](#an-application-on-aethers-starter) |
| `This request cannot be recorded: it holds [EMAIL_1] in an earlier answer ...` | The message goes on to say why, and [this table](#when-a-recording-is-refused) what to do |
| `@AetherCassette(alsoSecret = ...) names "...", and there is no property` | The name is misspelt or not set on this machine. A text goes into `alsoSecretValues` |
| `line 12: part of a configured secret value` | A name or another place that cannot be masked holds 12 or more characters of a secret. Take it out of what your application sends |
| `While recording, the values of these settings were masked as secrets: cache.key` | The setting has another value on this machine, or its value is an ordinary word. If it is no secret, name it in [`notSecret`](#keys-and-personal-data-in-cassettes) and record again |
| `No provider is called under @AetherSpringTest` | The application calls a provider's adapter itself. Call the use cases, or replace that bean in the test |
| `The application defines its own AetherRouter` | Leave that bean out of the test, for instance with a profile, or wrap the `AetherRouter` it is given |
| `The cassette was not written: provider "..." has no credentials on this machine` | Set the variable `apiKeyEnvVar` names in the routing file |
| `A MockLlm received a request that no scripted rule matches` | Script the mock for that provider. Often it is the fallback, reached because the primary failed. If the request is meant, call `gateway.expectUnmatchedRequests()` |
| `The application called Aether's router` or `a chat model` outside a test | Something calls a model while the application starts, or after the test ended. Nothing can answer it then |
| `Two tests run on the same application context at the same time` | Two JUnit runs in one JVM share Spring's contexts. Start all tests in one run |
| A placeholder in the routing file has no value | The slice reads the file as your application does. Set the variable's name as a test property: `@SpringBootTest(properties = "SUPPORT_ROUTE=...")` |
| `NoSuchBeanDefinitionException` or a type mismatch for `OpenAiChatModel` and the like | Inject `ChatModel` |

## Not there yet

- No cassette has been recorded against a real provider API by the project's own tests: recording is tested on stub servers. [Live verification](live-verification.md) of the adapters is separate.
- Recorded [timings](testkit.md#record-and-replay) are not replayed in Spring tests.
- The wait between retries that a provider does not ask for is not simulated. One it asks for with `Retry-After` passes on the virtual clock.
- Spring AI embedding, image and audio models are not recorded.
- The cache, quotas and guardrails of the gateway server are not part of the starter, and so not of these tests.

The [support assistant sample](../../examples/support-assistant/README.md) is a complete application tested this way. The decisions behind this page are in [ADR-044](../adr/044-testkit-in-spring-tests.md).
