package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.BreakerState;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.starter.AetherRouter;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import com.aether.gateway.testkit.VirtualClock;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.spring.app.SupportApplication;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.reactivestreams.Subscription;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.BaseSubscriber;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static com.aether.gateway.testkit.RequestMatchers.anyRequest;
import static org.assertj.core.api.Assertions.assertThat;

/** What a developer gets from the annotation, on an application whose routing file names real providers. */
@SpringBootTest(classes = SupportApplication.class, properties = {
        "aether.routing.circuit-breaker.window=4", "aether.routing.circuit-breaker.minimum-calls=2", "aether.routing.circuit-breaker.open-time=30s"})
@AetherSpringTest
class AetherSpringTestTest {

    @Autowired
    SupportApplication.Assistant assistant;

    @Test
    void aMockAnswersForAProviderOfTheRoutingFile(AetherTestGateway gateway, @AetherMock("primary") MockLlm primary) {
        primary.alwaysReplies(Reply.text("We open at 9am.").usage(1_000, 500));

        assertThat(assistant.answer("When do you open?")).isEqualTo("We open at 9am.");

        assertThat(primary.lastRequest().model()).isEqualTo("gpt-5-mini");
        assertThatAether(gateway).usedProvider("primary").totalTokens(1_500).madeNoExternalProviderCalls();
    }

    @Test
    void theApplicationsFallbackIsTestableInThreeLines(
            AetherTestGateway gateway, @AetherMock("primary") MockLlm primary, @AetherMock("fallback") MockLlm fallback) {
        primary.alwaysFails(Failure.serviceUnavailable());
        fallback.alwaysReplies("from the fallback");
        assertThat(assistant.answer("hello")).isEqualTo("from the fallback");

        assertThatAether(gateway).attempted("primary", "primary", "fallback").failedOverFrom("primary").to("fallback");
    }

    @Test
    void theTimeoutOfTheRoutingFileIsMeasuredOnTheTestsClock(
            AetherTestGateway gateway, VirtualClock clock, @AetherMock("primary") MockLlm primary, @AetherMock("fallback") MockLlm fallback) {
        primary.alwaysReplies(Reply.text("too late").after(Duration.ofSeconds(3)));
        fallback.alwaysReplies("in time");

        assertThat(assistant.answer("hello")).isEqualTo("in time");

        assertThat(gateway.lastCall().attempts().getFirst().errorType()).contains("provider_timeout");
        assertThat(clock).isSameAs(gateway.clock());
    }

    @RepeatedTest(3)
    void aCircuitOpensAsConfiguredAndIsClosedAgainForTheNextTest(
            AetherTestGateway gateway, VirtualClock clock, @AetherMock("primary") MockLlm primary, @AetherMock("fallback") MockLlm fallback) {
        assertThat(gateway.calls()).isEmpty();
        assertThat(primary.requests()).isEmpty();
        assertThat(gateway.circuitState("primary", "gpt-5-mini")).isEqualTo(BreakerState.CLOSED);
        primary.alwaysFails(Failure.serviceUnavailable());
        fallback.alwaysReplies("from the fallback");

        assistant.answer("one");
        assistant.answer("two");

        assertThat(gateway.circuitState("primary", "gpt-5-mini")).isEqualTo(BreakerState.OPEN);
        assertThatAether(gateway).skippedOpenCircuit("primary");
        clock.advance(Duration.ofSeconds(31));
        primary.reset().alwaysReplies("back again");
        assertThat(assistant.answer("three")).isEqualTo("back again");
    }

    @Test
    void theApplicationsRouterForgetsTheFailuresOfTheRunningTest(
            @Autowired AetherRouter router, AetherTestGateway gateway, @AetherMock("primary") MockLlm primary, @AetherMock("fallback") MockLlm fallback) {
        primary.alwaysFails(Failure.serviceUnavailable());
        fallback.alwaysReplies("from the fallback");
        assistant.answer("one");
        assistant.answer("two");
        assertThat(gateway.circuitState("primary", "gpt-5-mini")).isEqualTo(BreakerState.OPEN);

        router.forgetFailures();

        assertThat(gateway.circuitState("primary", "gpt-5-mini")).isEqualTo(BreakerState.CLOSED);
    }

    @BeforeAll
    static void betweenTestsThereIsNothingToForget(@Autowired AetherRouter router) {
        router.forgetFailures();
    }

    @Test
    void callsArePricedWithTheApplicationsPrices(AetherTestGateway gateway, @AetherMock("primary") MockLlm primary) {
        primary.alwaysReplies(Reply.text("hi").usage(1_000, 500));

        assistant.answer("hello");

        assertThat(gateway.lastCall().estimatedCostUsd()).hasValueSatisfying(usd -> assertThat(usd).isEqualByComparingTo("0.00125"));
    }

    @Test
    void streamsAndEmbeddingsGoThroughTheSameGateway(
            @Autowired ChatStreamUseCase streams, @Autowired EmbeddingUseCase embeddings, AetherTestGateway gateway,
            @AetherMock("primary") MockLlm primary, @AetherMock("spare") MockLlm spare) {
        primary.alwaysReplies("piece by piece");
        spare.embeds(3);

        String streamed = JdkFlowAdapter.flowPublisherToFlux(streams.stream(new ChatCompletionRequest("support", List.of(new ChatMessage("user", "hi")), true)))
                .collectList().block(Duration.ofSeconds(10)).stream().map(chunk -> chunk.deltaContent()).collect(Collectors.joining());

        assertThat(streamed).isEqualTo("piece by piece");
        assertThat(embeddings.embed(new EmbeddingRequest("search", List.of("text"), null))).isInstanceOf(EmbeddingOutcome.Success.class);
        assertThat(gateway.calls()).hasSize(2);
    }

    @Test
    void eachSubscriptionOfAStreamIsACallOfItsOwnAndOneGivenUpAtOnceCostsNothing(
            @Autowired ChatStreamUseCase streams, AetherTestGateway gateway, @AetherMock("primary") MockLlm primary) {
        primary.alwaysReplies(Reply.text("piece by piece").usage(1_000, 500));
        var stream = JdkFlowAdapter.flowPublisherToFlux(
                streams.stream(new ChatCompletionRequest("support", List.of(new ChatMessage("user", "hi")), true)));
        assertThat(gateway.calls()).as("not subscribed to").isEmpty();

        stream.subscribe(new BaseSubscriber<>() {
            @Override
            protected void hookOnSubscribe(Subscription subscription) {
                subscription.cancel();
            }
        });
        assertThat(gateway.calls()).as("given up at once").allSatisfy(call ->
                assertThat(call.estimatedCostUsd().orElse(BigDecimal.ZERO)).isEqualByComparingTo(BigDecimal.ZERO));
        int givenUp = gateway.calls().size();
        stream.blockLast(Duration.ofSeconds(10));
        stream.blockLast(Duration.ofSeconds(10));

        assertThat(gateway.calls()).hasSize(givenUp + 2);
        assertThat(gateway.calls().subList(givenUp, givenUp + 2)).allSatisfy(call ->
                assertThat(call.estimatedCostUsd()).hasValueSatisfying(usd -> assertThat(usd).isEqualByComparingTo("0.00125")));
    }

    /** The only provider of its route, so that there is nobody else to ask instead of waiting. */
    private static ProviderResponse askTheSpare(ChatCompletionUseCase chat) {
        return chat.complete(new ChatCompletionRequest("search", List.of(new ChatMessage("user", "hi")), false));
    }

    @Test
    void theWaitAProviderAsksForPassesOnTheTestsClock(
            @Autowired ChatCompletionUseCase chat, AetherTestGateway gateway, VirtualClock clock, @AetherMock("spare") MockLlm spare) {
        spare.when(anyRequest()).thenFail(Failure.rateLimited(Duration.ofSeconds(1))).thenReply("after the wait");
        Instant before = clock.instant();

        assertThat(askTheSpare(chat)).isInstanceOf(ProviderResponse.Completion.class);

        assertThatAether(gateway).attempted("spare", "spare");
        assertThat(Duration.between(before, clock.instant())).isEqualTo(Duration.ofSeconds(1));
    }

    @Nested
    @TestPropertySource(properties = "aether.routing.retry-after.max-wait=500ms")
    class WithAShorterLongestWait {

        @Test
        void aProviderThatAsksForMoreIsNotAskedAgain(
                @Autowired ChatCompletionUseCase chat, AetherTestGateway gateway, @AetherMock("spare") MockLlm spare) {
            spare.when(anyRequest()).thenFail(Failure.rateLimited(Duration.ofSeconds(1))).thenReply("after the wait");

            assertThat(askTheSpare(chat)).isInstanceOf(ProviderResponse.ProviderError.class);

            assertThatAether(gateway).attempted("spare");
        }
    }

    @Nested
    class WithFieldsAndLifecycleMethods {

        AetherTestGateway gateway;
        @AetherMock("primary")
        private MockLlm primary;

        @BeforeEach
        void script(@AetherMock("primary") MockLlm same) {
            same.alwaysReplies("scripted before the test");
        }

        @Test
        void fieldsAreThoseOfTheRunningTest(AetherTestGateway parameter) {
            assertThat(gateway).isSameAs(parameter);
            assertThat(primary).isSameAs(gateway.mock("primary"));
            assertThat(assistant.answer("hello")).isEqualTo("scripted before the test");
        }
    }
}
