---
title: "Quickstart: a failover test"
description: "From a Spring Boot application that calls an LLM to a passing failover test: one dependency, one routing file, one annotated test, with no API key and no network."
sidebar:
  order: 12
  badge:
    text: Experimental
    variant: caution
---

You have a Spring Boot application that calls an LLM. This page ends with a test that takes its first provider down and shows that your code still gets an answer. It needs no API key and no network.

[Experimental](feature-status.md#experimental) · The TestKit is new and **not yet released**: it is not in 1.6.0 or on Maven Central. The API may change in a minor release.

The test is about [Aether's failover](routing.md#which-failures-fail-over), so the application has to call the model through [Aether's Spring Boot starter](../spring-boot-starter.md). If yours uses Spring AI without Aether, there is no Aether failover to test, but you can [record its model calls and replay them](testkit-spring.md#a-spring-ai-application-without-aether).

## 1. Add the dependency

You need Java 21 or newer, Spring Boot 4.1 and `spring-boot-starter-test`. Until the first release that has the TestKit, build the libraries from a checkout of the repository:

```bash
# publishes version 0.0.0-SNAPSHOT to ~/.m2
cd aether-gateway && ./gradlew publishToMavenLocal
```

Then use that one version for both the starter and the TestKit:

```kotlin
repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    implementation("io.github.ashish-codejourney:aether-spring-boot-starter:0.0.0-SNAPSHOT")
    testImplementation("io.github.ashish-codejourney:aether-testkit-spring:0.0.0-SNAPSHOT")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
```

With Maven, `mvn` reads `~/.m2` already: add `aether-spring-boot-starter`, and `aether-testkit-spring` in the `test` scope, both in version `0.0.0-SNAPSHOT`.

## 2. Name two providers

`src/main/resources/routing.yaml` sends the alias `support` to one provider, then to another. Any two [provider types](providers.md) will do:

```yaml
providers:
  primary:
    type: gemini
    apiKeyEnvVar: GEMINI_API_KEY
  fallback:
    type: mistral
    apiKeyEnvVar: MISTRAL_API_KEY

routes:
  - alias: support
    chain:
      - { provider: primary, model: gemini-2.5-flash }
      - { provider: fallback, model: mistral-small-latest }
```

Your application asks for `support`, for example in this bean:

```java
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
record SupportAssistant(ChatCompletionUseCase chat) {

    String answer(String question) {
        return chat.complete(new ChatCompletionRequest("support", List.of(new ChatMessage("user", question)), false))
                instanceof ProviderResponse.Completion completion ? completion.response().choices().getFirst().message().content() : "Please call us.";
    }
}
```

## 3. Write the test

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

Run it with `./gradlew test` or `mvn test`. `@AetherSpringTest` reads your routing file and puts a scripted [`MockLlm`](testkit.md#scripting-a-provider) behind each provider in it. The router is the production one.

## What the test proves

- **Your routing file sends `support` to `primary`, then to `fallback`.** The mocks are named after your providers, so a renamed or reordered chain shows.
- **A 503 from `primary` moves the call on.** That is what `failedOverFrom("primary").to("fallback")` says. With the starter's default of one retry, `primary` is tried twice before the router moves on.
- **Your code receives the fallback's answer.** The first assertion says so. The failover assertion alone says only that the router moved on, [not who answered](testkit.md#assertions).

## What it does not prove

- That a real provider accepts your requests, your key or your model names. No provider is called.
- That production accepts your provider hosts. A test does not look them up, so [a routing file can pass here and be refused there](testkit-spring.md#an-application-on-aethers-starter).
- Anything about calls that do not go through Aether, such as your own HTTP client. They reach the network as usual. A context with a Spring AI model of its own [does not start](testkit-spring.md#an-application-on-aethers-starter) unless you allow it.

## Next

| To | Read |
|---|---|
| Script answers, tool calls, streams and requests by content | [Scripting a provider](testkit.md#scripting-a-provider) |
| Rate limits, `Retry-After`, timeouts, broken streams, circuit breakers, time without waiting | [Simulating failures](testkit.md#simulating-failures) and [Time](testkit.md#time) |
| Record real answers once and replay them; what is masked | [Record and replay](testkit.md#record-and-replay), [what is masked](testkit.md#what-is-masked) and [when a recording is refused](testkit-spring.md#when-a-recording-is-refused) |
| Everything the Spring slice does, and what it cannot see | [TestKit in Spring tests](testkit-spring.md) |
| Test without Spring | [The TestKit's first test](testkit.md#a-first-test) |
| Read a complete application tested this way | [Support assistant sample](../../examples/support-assistant/README.md) |

No cassette has been recorded against a real provider API by this project's own tests: recording is tested against stub servers. Calls to live providers are [checked separately](live-verification.md), and not through the TestKit.
