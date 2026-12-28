package com.aether.gateway.testkit;

import java.util.Optional;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.ParameterizedTest;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.core.domain.BreakerState;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.echo.EchoProviderAdapter;
import org.junit.jupiter.api.Test;
import reactor.adapter.JdkFlowAdapter;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static com.aether.gateway.testkit.Attempt.Outcome.FAILED;
import static com.aether.gateway.testkit.Attempt.Outcome.FAILED_OVER;
import static com.aether.gateway.testkit.Attempt.Outcome.SERVED;
import static com.aether.gateway.testkit.RequestMatchers.anyRequest;
import static com.aether.gateway.testkit.RequestMatchers.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AetherTestGatewayTest {

    private static MockLlm down(String name) {
        return MockLlm.named(name).alwaysFails(Failure.serviceUnavailable());
    }

    private static MockLlm replying(String name, String text) {
        return MockLlm.named(name).alwaysReplies(text);
    }

    @Test
    void aPrimaryOutageIsServedByTheFallbackWithNoNetwork() {
        MockLlm primary = down("primary");
        MockLlm fallback = replying("fallback", "Refund approved");
        AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);

        ChatResult result = gateway.chat("gpt-4o", "Can I get a refund?");

        assertThat(result.text()).isEqualTo("Refund approved");
        assertThat(result.servedBy()).contains("fallback");
        GatewayCall call = gateway.lastCall();
        assertThat(call.servedBy()).contains("fallback");
        assertThat(call.attempts()).extracting(Attempt::provider).containsExactly("primary", "fallback");
        assertThat(call.attempts()).extracting(Attempt::outcome).containsExactly(FAILED_OVER, SERVED);
        assertThat(call.attempts().get(0).errorType()).contains("provider_error");
        assertThat(gateway.providerInteractions()).allMatch(ProviderInteraction::simulated);
    }

    @Test
    void withoutRoutesAnyModelGoesToTheProvidersInOrderUnderItsOwnName() {
        MockLlm primary = replying("primary", "hi");
        AetherTestGateway gateway = AetherTestGateway.of(primary, replying("fallback", "unused"));

        gateway.chat("some-model", "hello");

        assertThat(primary.lastRequest().model()).isEqualTo("some-model");
    }

    @Test
    void aRouteNamesItsProvidersInFailoverOrder() {
        MockLlm a = down("a");
        MockLlm b = replying("b", "from b");
        MockLlm c = replying("c", "from c");
        AetherTestGateway gateway = AetherTestGateway.builder().providers(a, b, c).route("smart", "c", "a").build();

        assertThat(gateway.chat("smart", "hello").servedBy()).contains("c");
        assertThat(b.callCount()).isZero();
    }

    @Test
    void aFullRouteConfigSendsEachProviderItsOwnUpstreamModel() {
        MockLlm openai = down("openai");
        MockLlm anthropic = replying("anthropic", "bonjour");
        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(openai, anthropic)
                .route(new RouteConfig("smart", List.of(
                        new ChainMember("openai", "gpt-4o", null),
                        new ChainMember("anthropic", "claude-sonnet-4-5", null))))
                .build();

        gateway.chat("smart", "hello");

        assertThat(openai.lastRequest().model()).isEqualTo("gpt-4o");
        assertThat(anthropic.lastRequest().model()).isEqualTo("claude-sonnet-4-5");
        assertThat(gateway.lastCall().attempts()).extracting(Attempt::model).containsExactly("gpt-4o", "claude-sonnet-4-5");
    }

    @Test
    void onceRoutesAreDeclaredAnUnroutedModelIsAnUnknownRoute() {
        AetherTestGateway gateway = AetherTestGateway.builder().provider(replying("primary", "hi")).route("smart", "primary").build();

        ChatResult result = gateway.chat("other", "hello");

        assertThat(result.error().orElseThrow().errorCode()).isEqualTo("unknown_route");
        assertThat(gateway.lastCall().errorCode()).contains("unknown_route");
        assertThat(gateway.lastCall().attempts()).isEmpty();
    }

    @Test
    void aProviderIsTriedOnceByDefaultAndRetriedWhenRetriesAreConfigured() {
        MockLlm flaky = MockLlm.named("primary");
        flaky.when(anyRequest()).thenFail(Failure.rateLimited()).thenReply("second time lucky");
        AetherTestGateway withRetry = AetherTestGateway.builder().provider(flaky).maxRetriesPerProvider(1).build();

        ChatResult result = withRetry.chat("gpt-4o", "hello");

        assertThat(result.text()).isEqualTo("second time lucky");
        assertThat(withRetry.lastCall().attempts()).extracting(Attempt::provider).containsExactly("primary", "primary");
        assertThat(withRetry.lastCall().attempts()).extracting(Attempt::outcome).containsExactly(FAILED_OVER, SERVED);

        AetherTestGateway withoutRetry = AetherTestGateway.of(down("primary"), replying("fallback", "hi"));
        withoutRetry.chat("gpt-4o", "hello");
        assertThat(withoutRetry.lastCall().attempts()).hasSize(2);
    }

    @Test
    void aServerErrorFailsOverWhetherOrNotTheCallIsStreamed() {
        AetherTestGateway gateway = AetherTestGateway.of(
                MockLlm.named("primary").alwaysFails(Failure.serverError()), replying("fallback", "from fallback"));

        assertThat(gateway.chat("gpt-4o", "hello").servedBy()).contains("fallback");
        assertThat(gateway.lastCall().attempts().get(0).errorType()).contains("provider_error");
        assertThat(gateway.stream("gpt-4o", "hello").text()).isEqualTo("from fallback");
    }

    @Test
    void aTerminalProviderErrorIsReturnedWithoutFailingOver() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.status(400));
        MockLlm fallback = replying("fallback", "unused");
        AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);

        ChatResult result = gateway.chat("gpt-4o", "hello");

        assertThat(result.succeeded()).isFalse();
        assertThat(result.error().orElseThrow().httpStatus()).isEqualTo(400);
        assertThat(fallback.callCount()).isZero();
        assertThat(gateway.lastCall().attempts()).extracting(Attempt::outcome).containsExactly(FAILED);
        assertThatThrownBy(result::text)
                .isInstanceOf(AssertionError.class)
                .hasMessageStartingWith("Expected a completion but the call failed with provider_error (HTTP 400): 400 Bad Request");
    }

    @Test
    void whenEveryProviderIsDownTheCallFailsWithNoHealthyProvider() {
        AetherTestGateway gateway = AetherTestGateway.of(down("primary"), down("fallback"));

        ChatResult result = gateway.chat("gpt-4o", "hello");

        assertThat(result.error().orElseThrow().errorCode()).isEqualTo("no_healthy_provider");
        assertThat(gateway.lastCall().servedBy()).isEmpty();
        assertThat(gateway.lastCall().attempts()).extracting(Attempt::outcome).containsExactly(FAILED_OVER, FAILED);
    }

    @Test
    void theCircuitOpensAfterRepeatedFailuresAndProbesAgainOnceTheVirtualClockPassesTheWait() {
        MockLlm primary = MockLlm.named("primary");
        primary.when(anyRequest()).thenFail(Failure.serviceUnavailable()).thenFail(Failure.serviceUnavailable()).thenReply("recovered");
        AetherTestGateway gateway = AetherTestGateway.of(primary, replying("fallback", "from fallback"));

        gateway.chat("gpt-4o", "1");
        gateway.chat("gpt-4o", "2");
        assertThat(gateway.circuitState("primary", "gpt-4o")).isEqualTo(BreakerState.OPEN);

        gateway.chat("gpt-4o", "3");
        assertThat(primary.callCount()).isEqualTo(2);
        Attempt skipped = gateway.lastCall().attempts().get(0);
        assertThat(skipped.provider()).isEqualTo("primary");
        assertThat(skipped.errorType()).contains("circuit_open");
        assertThat(skipped.interaction()).isEmpty();

        gateway.clock().advance(Duration.ofSeconds(6));
        assertThat(gateway.chat("gpt-4o", "4").servedBy()).contains("primary");
        assertThat(gateway.circuitState("primary", "gpt-4o")).isEqualTo(BreakerState.CLOSED);
    }

    @Test
    void oneFailureAmongSuccessesDoesNotOpenTheCircuitByDefaultOnlyTwoInARowDo() {
        MockLlm primary = MockLlm.named("primary");
        primary.when(anyRequest())
                .thenReply("ok").thenFail(Failure.serviceUnavailable()).thenReply("ok").thenFail(Failure.serviceUnavailable());
        AetherTestGateway gateway = AetherTestGateway.of(primary, replying("fallback", "from fallback"));

        gateway.chat("gpt-4o", "1");
        gateway.chat("gpt-4o", "2");
        assertThat(gateway.circuitState("primary", "gpt-4o")).isEqualTo(BreakerState.CLOSED);
        gateway.chat("gpt-4o", "3");
        gateway.chat("gpt-4o", "4");
        assertThat(gateway.circuitState("primary", "gpt-4o")).isEqualTo(BreakerState.CLOSED);

        gateway.chat("gpt-4o", "5");

        assertThat(gateway.circuitState("primary", "gpt-4o")).isEqualTo(BreakerState.OPEN);
    }

    @Test
    void circuitSettingsCanBeChanged() {
        MockLlm primary = down("primary");
        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(primary, replying("fallback", "hi"))
                .circuitBreaker(CircuitSettings.opensAfter(3).openFor(Duration.ofMinutes(1)))
                .build();

        gateway.chat("gpt-4o", "1");
        gateway.chat("gpt-4o", "2");
        assertThat(gateway.circuitState("primary", "gpt-4o")).isEqualTo(BreakerState.CLOSED);
        gateway.chat("gpt-4o", "3");
        assertThat(gateway.circuitState("primary", "gpt-4o")).isEqualTo(BreakerState.OPEN);

        gateway.clock().advance(Duration.ofSeconds(30));
        gateway.chat("gpt-4o", "4");
        assertThat(primary.callCount()).isEqualTo(3);
    }

    @Test
    void aCircuitCanBeForcedOpenAndClosedAgain() {
        MockLlm primary = replying("primary", "from primary");
        AetherTestGateway gateway = AetherTestGateway.of(primary, replying("fallback", "from fallback"));

        gateway.openCircuit("primary");
        assertThat(gateway.chat("gpt-4o", "1").servedBy()).contains("fallback");
        assertThat(gateway.chat("another-model", "2").servedBy()).contains("fallback");
        assertThat(gateway.circuitState("primary", "gpt-4o")).isEqualTo(BreakerState.OPEN);
        assertThat(primary.callCount()).isZero();

        gateway.closeCircuit("primary");
        assertThat(gateway.chat("gpt-4o", "3").servedBy()).contains("primary");
    }

    @Test
    void aTimeoutThatFitsTheBudgetFailsOverAndTheCallTakesThatLongOnTheVirtualClock() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.timeout(Duration.ofSeconds(2)));
        AetherTestGateway gateway = AetherTestGateway.of(primary, MockLlm.named("fallback").alwaysReplies(Reply.text("late").after(Duration.ofMillis(500))));

        ChatResult result = gateway.chat("gpt-4o", "hello");

        assertThat(result.servedBy()).contains("fallback");
        assertThat(gateway.lastCall().duration()).isEqualTo(Duration.ofMillis(2500));
        assertThat(gateway.lastCall().attempts().get(0).errorType()).contains("provider_timeout");
    }

    @Test
    void aTimeoutThatUsesUpTheBudgetLeavesNoTimeToFailOver() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.timeout(Duration.ofSeconds(30)));
        MockLlm fallback = replying("fallback", "unused");
        AetherTestGateway gateway = AetherTestGateway.builder().providers(primary, fallback).timeoutBudget(Duration.ofSeconds(10)).build();

        ChatResult result = gateway.chat("gpt-4o", "hello");

        assertThat(result.error().orElseThrow().errorCode()).isEqualTo("provider_timeout");
        assertThat(result.error().orElseThrow().httpStatus()).isEqualTo(504);
        assertThat(fallback.callCount()).isZero();
    }

    @Test
    void aReplySlowerThanTheGatewaysLimitOnOneAttemptIsATimeoutAndTheCallFailsOver() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(Reply.text("too late").after(Duration.ofMinutes(6)));
        AetherTestGateway gateway = AetherTestGateway.of(primary, replying("fallback", "in time"));

        ChatResult result = gateway.chat("gpt-4o", "hello");

        assertThat(result.servedBy()).contains("fallback");
        assertThat(gateway.lastCall().attempts().get(0).errorType()).contains("provider_timeout");
    }

    @Test
    void logsEveryCallWithItsModelTokensDurationAndProviderInteractions() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(Reply.text("hi").usage(12, 4).after(Duration.ofMillis(300)));
        AetherTestGateway gateway = AetherTestGateway.of(primary);

        gateway.chat("gpt-4o", "first");
        gateway.chat("gpt-4o-mini", "second");

        assertThat(gateway.calls()).hasSize(2);
        assertThat(gateway.calls()).extracting(GatewayCall::number).containsExactly(1, 2);
        assertThat(gateway.calls()).extracting(GatewayCall::model).containsExactly("gpt-4o", "gpt-4o-mini");
        GatewayCall call = gateway.calls().get(0);
        assertThat(call.operation()).isEqualTo(Operation.CHAT);
        assertThat(call.succeeded()).isTrue();
        assertThat(call.usage()).isEqualTo(Usage.of(12, 4));
        assertThat(call.duration()).isEqualTo(Duration.ofMillis(300));
        assertThat(call.estimatedCostUsd()).isEmpty();
        assertThat(call.attempts().get(0).interaction().orElseThrow()).isInstanceOfSatisfying(ProviderInteraction.Chat.class, chat -> {
            assertThat(chat.provider()).isEqualTo("primary");
            assertThat(chat.request().messages().get(0).content()).isEqualTo("first");
            assertThat(chat.response()).isInstanceOf(ProviderResponse.Completion.class);
            assertThat(chat.latency()).isEqualTo(Duration.ofMillis(300));
            assertThat(chat.simulated()).isTrue();
        });
        assertThat(gateway.providerInteractions()).extracting(ProviderInteraction::id).containsExactly(1, 2);
    }

    @Test
    void lastCallFailsWhenNothingWasCalled() {
        assertThatThrownBy(() -> AetherTestGateway.of(replying("primary", "hi")).lastCall())
                .isInstanceOf(AssertionError.class)
                .hasMessage("No call has gone through this gateway yet");
    }

    @Test
    void estimatesCostFromTheServingProvidersPrice() {
        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(down("primary"), MockLlm.named("fallback").alwaysReplies(Reply.text("hi").usage(1_000, 500)))
                .price("primary", "gpt-4o", "100.00", "100.00")
                .price("fallback", "gpt-4o", "2.50", "10.00")
                .build();

        gateway.chat("gpt-4o", "hello");

        assertThat(gateway.lastCall().estimatedCostUsd().orElseThrow()).isEqualByComparingTo(new BigDecimal("0.0075"));
    }

    @Test
    void isTheChatUseCaseAnApplicationIsWiredWith() {
        AetherTestGateway gateway = AetherTestGateway.of(replying("primary", "hi"));
        ChatCompletionUseCase useCase = gateway;

        ProviderResponse response = useCase.complete(new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "hello")), false));

        assertThat(response).isInstanceOf(ProviderResponse.Completion.class);
        assertThat(gateway.calls()).hasSize(1);
    }

    @Test
    void streamsThroughTheRouterFailingOverBeforeTheFirstChunk() {
        MockLlm primary = down("primary");
        MockLlm fallback = MockLlm.named("fallback").alwaysReplies(Reply.text("Refund approved").usage(9, 2));
        AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);

        StreamResult result = gateway.stream("gpt-4o", "Can I get a refund?");

        assertThat(result.completed()).isTrue();
        assertThat(result.text()).isEqualTo("Refund approved");
        assertThat(result.servedBy()).contains("fallback");
        assertThat(fallback.lastRequest().stream()).isTrue();
        GatewayCall call = gateway.lastCall();
        assertThat(call.operation()).isEqualTo(Operation.STREAM);
        assertThat(call.servedBy()).contains("fallback");
        assertThat(call.usage()).isEqualTo(Usage.of(9, 2));
        assertThat(call.attempts()).extracting(Attempt::outcome).containsExactly(FAILED_OVER, SERVED);
        assertThat(call.attempts().get(1).interaction().orElseThrow()).isInstanceOfSatisfying(ProviderInteraction.Stream.class, stream -> {
            assertThat(stream.chunks()).hasSize(2);
            assertThat(stream.error()).isEmpty();
        });
    }

    @Test
    void aStreamThatBreaksAfterItsFirstChunkReachesTheCallerBrokenAndIsLoggedAsFailed() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(Reply.text("one two three").streamedAs(Streaming.byWord().dropAfter(1)));
        MockLlm fallback = replying("fallback", "unused");
        AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);

        StreamResult result = gateway.stream("gpt-4o", "hello");

        assertThat(result.text()).isEqualTo("one ");
        assertThat(result.completed()).isFalse();
        assertThat(fallback.callCount()).isZero();
        assertThat(gateway.lastCall().succeeded()).isFalse();
        assertThat(gateway.lastCall().errorCode()).contains("provider_connection_lost");
        assertThat(gateway.lastCall().servedBy()).contains("primary");
    }

    @Test
    void aSlowStreamTakesItsTimeOnTheVirtualClock() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(
                Reply.text("one two three").streamedAs(Streaming.byWord().delayBetweenChunks(Duration.ofSeconds(4))));
        AetherTestGateway gateway = AetherTestGateway.of(primary);

        gateway.stream("gpt-4o", "hello");

        assertThat(gateway.lastCall().duration()).isEqualTo(Duration.ofSeconds(8));
    }

    @Test
    void aRequestNoMockIsScriptedForFailsTheTestNotTheProvider() {
        AetherTestGateway gateway = AetherTestGateway.of(MockLlm.named("primary"), replying("fallback", "unused"));

        assertThatThrownBy(() -> gateway.chat("gpt-4o", "hello")).isInstanceOf(UnmatchedRequestError.class);
        assertThatThrownBy(() -> gateway.stream("gpt-4o", "hello")).isInstanceOf(UnmatchedRequestError.class);
    }

    @Test
    void anUnscriptedFallbackReachedMidStreamFailsTheTestToo() {
        AetherTestGateway gateway = AetherTestGateway.of(down("primary"), MockLlm.named("fallback"));

        assertThatThrownBy(() -> gateway.stream("gpt-4o", "hello")).isInstanceOf(UnmatchedRequestError.class);
    }

    @Test
    void aBudgetThatIsUsedUpRejectsTheNextCallBeforeAnyProviderIsTried() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(Reply.text("hi").usage(80, 40));
        AetherTestGateway gateway = AetherTestGateway.builder().provider(primary).monthlyTokenBudget(100).build();

        assertThat(gateway.chat("gpt-4o", "first").succeeded()).isTrue();
        ChatResult rejected = gateway.chat("gpt-4o", "second");

        assertThat(rejected.error().orElseThrow()).satisfies(error -> {
            assertThat(error.errorCode()).isEqualTo("budget_exceeded");
            assertThat(error.httpStatus()).isEqualTo(429);
            assertThat(error.message()).isEqualTo("Quota exceeded: budget_exceeded");
        });
        assertThat(primary.callCount()).isEqualTo(1);
        assertThat(gateway.lastCall().attempts()).isEmpty();
        assertThat(gateway.lastCall().errorCode()).contains("budget_exceeded");
    }

    @Test
    void aStreamIsChargedAndRejectedTheSameWay() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(Reply.text("hi").usage(80, 40));
        AetherTestGateway gateway = AetherTestGateway.builder().provider(primary).monthlyTokenBudget(100).build();

        assertThat(gateway.stream("gpt-4o", "first").completed()).isTrue();
        StreamResult rejected = gateway.stream("gpt-4o", "second");

        assertThat(rejected.error().orElseThrow()).hasMessage("Quota exceeded: budget_exceeded");
        assertThat(primary.callCount()).isEqualTo(1);
    }

    @Test
    void anyQuotaPortCanBePluggedInIncludingOneThatAlwaysRejects() {
        MockLlm primary = replying("primary", "unused");
        AetherTestGateway gateway = AetherTestGateway.builder().provider(primary).quota(TestQuota.rejecting("rps_exceeded")).build();

        assertThat(gateway.chat("gpt-4o", "hello").error().orElseThrow().errorCode()).isEqualTo("rps_exceeded");
        assertThat(primary.callCount()).isZero();
    }

    @Test
    void routesEmbeddingsWithTheSameFailover() {
        MockLlm primary = MockLlm.named("primary").embeddingsFail(Failure.serviceUnavailable());
        MockLlm fallback = MockLlm.named("fallback").embeds(4);
        AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);

        EmbeddingOutcome outcome = gateway.embed("embed-small", "hello", "world");

        assertThat(outcome).isInstanceOfSatisfying(EmbeddingOutcome.Success.class, success -> {
            assertThat(success.servedByProvider()).isEqualTo("fallback");
            assertThat(success.response().data()).hasSize(2);
        });
        GatewayCall call = gateway.lastCall();
        assertThat(call.operation()).isEqualTo(Operation.EMBEDDING);
        assertThat(call.servedBy()).contains("fallback");
        assertThat(call.attempts()).extracting(Attempt::provider).containsExactly("primary", "fallback");
        assertThat(call.attempts()).extracting(Attempt::outcome).containsExactly(FAILED_OVER, SERVED);
        assertThat(call.usage().promptTokens()).isEqualTo(2);
    }

    @Test
    void recordsCallsToAnAdapterThatIsNotAMockAsNotSimulated() {
        ProviderAdapter echo = new EchoProviderAdapter("echo");
        AetherTestGateway gateway = AetherTestGateway.of(echo);

        assertThat(gateway.chat("gpt-4o", "hello").text()).isEqualTo("Echo: hello");
        assertThat(gateway.providerInteractions()).extracting(ProviderInteraction::simulated).containsExactly(false);
    }

    @Test
    void givesBackItsMocksByName() {
        MockLlm primary = replying("primary", "hi");
        AetherTestGateway gateway = AetherTestGateway.of(primary, new EchoProviderAdapter("echo"));

        assertThat(gateway.mock("primary")).isSameAs(primary);
        assertThatThrownBy(() -> gateway.mock("secondary"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("No mock provider named \"secondary\" in this gateway. Mock providers: [primary]");
    }

    @Test
    void mocksSpendTheirLatencyOnTheGatewaysClock() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(Reply.text("hi").after(Duration.ofSeconds(3)));
        AetherTestGateway gateway = AetherTestGateway.of(primary);

        gateway.chat("gpt-4o", "hello");

        assertThat(gateway.clock().elapsed()).isEqualTo(Duration.ofSeconds(3));
        assertThat(primary.clock()).isSameAs(gateway.clock());
    }

    @Test
    void rejectsAGatewayThatCouldNotRoute() {
        assertThatThrownBy(() -> AetherTestGateway.builder().build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("A test gateway needs at least one provider");
        assertThatThrownBy(() -> AetherTestGateway.of(replying("primary", "a"), replying("primary", "b")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Two providers are named \"primary\"; provider names must be unique");
        assertThatThrownBy(() -> AetherTestGateway.builder().provider(replying("primary", "a")).route("smart", "primary", "backup").build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Route \"smart\" uses provider \"backup\", which this gateway does not have. Providers: [primary]");
    }

    @Test
    void refusesCallsOnceClosedSoAGatewayCannotLeakIntoAnotherTest() {
        AetherTestGateway gateway = AetherTestGateway.of(replying("primary", "hi"));

        gateway.close();

        assertThatThrownBy(() -> gateway.chat("gpt-4o", "hello"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("This test gateway is closed. Each test gets its own gateway; do not keep one in a static or shared field.");
    }

    @Test
    void keepsConcurrentCallsApartInTheLog() throws Exception {
        MockLlm primary = MockLlm.named("primary");
        primary.when(request().lastUserMessageContains("fail")).thenFail(Failure.serviceUnavailable());
        primary.when(anyRequest()).thenAnswer(r -> Reply.text("primary:" + r.messages().get(0).content()));
        MockLlm fallback = MockLlm.named("fallback");
        fallback.when(anyRequest()).thenAnswer(r -> Reply.text("fallback:" + r.messages().get(0).content()));
        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(primary, fallback)
                .circuitBreaker(CircuitSettings.opensAfter(10_000))
                .build();

        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            List<Future<String>> answers = threads.invokeAll(IntStream.range(0, 200)
                    .<Callable<String>>mapToObj(i -> () -> i % 2 == 0
                            ? gateway.chat("gpt-4o", "ok-" + i).text()
                            : gateway.stream("gpt-4o", "fail-" + i).text())
                    .toList());
            for (int i = 0; i < answers.size(); i++) {
                assertThat(answers.get(i).get()).isEqualTo(i % 2 == 0 ? "primary:ok-" + i : "fallback:fail-" + i);
            }
        }

        assertThat(gateway.calls()).hasSize(200);
        assertThat(gateway.calls()).extracting(GatewayCall::number).containsExactlyElementsOf(IntStream.rangeClosed(1, 200).boxed().toList());
        assertThat(gateway.calls()).allSatisfy(call -> {
            if (call.operation() == Operation.CHAT) {
                assertThat(call.attempts()).extracting(Attempt::provider).containsExactly("primary");
            } else {
                assertThat(call.attempts()).extracting(Attempt::provider).containsExactly("primary", "fallback");
                assertThat(call.attempts()).extracting(Attempt::outcome).containsExactly(FAILED_OVER, SERVED);
            }
            assertThat(call.attempts()).allSatisfy(attempt -> assertThat(attempt.interaction()).isPresent());
        });
        assertThat(gateway.providerInteractions()).hasSize(300);
    }

    /** A provider whose stream answers its cancellation with a failure before the cancel has returned, as an HTTP client can. */
    private static final class FailingWhenCancelled implements ProviderAdapter {
        @Override
        public String providerName() {
            return "primary";
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            throw new UnsupportedOperationException("streaming-only fake");
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
                @Override
                public void request(long count) {
                }

                @Override
                public void cancel() {
                    subscriber.onError(new ProviderStreamException(502, "provider_invalid_response", "the call was cancelled", true));
                }
            });
        }
    }

    @Test
    void aStreamTheCallerCancelledIsShownAsCancelledWhateverTheProviderAnswersItWith() {
        AetherTestGateway gateway = AetherTestGateway.of(new FailingWhenCancelled());

        JdkFlowAdapter.flowPublisherToFlux(gateway.stream(Requests.user("Hello"))).subscribe().dispose();

        assertThat(gateway.providerInteractions()).singleElement().isInstanceOfSatisfying(ProviderInteraction.Stream.class, stream -> {
            assertThat(stream.cancelled()).isTrue();
            assertThat(stream.error()).isEmpty();
        });
    }

    private static final List<ProviderAttemptObserver> BROKEN_OBSERVERS = List.of(
            attempt -> {
                throw new IllegalStateException("observer broke");
            },
            attempt -> null,
            attempt -> outcome -> {
                throw new IllegalStateException("observer broke");
            });

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void aCallIsRecordedInFullWhateverTheApplicationsObserverDoes(int broken) {
        AetherTestGateway gateway = AetherTestGateway.of(down("primary"), replying("fallback", "hi"));
        ChatCompletionRequest request = new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "hello")), false);

        gateway.complete(request, BROKEN_OBSERVERS.get(broken));
        assertThat(gateway.lastCall().attempts()).extracting(Attempt::outcome).containsExactly(FAILED_OVER, SERVED);
        assertThat(gateway.lastCall().attempts()).allSatisfy(attempt -> assertThat(attempt.interaction()).isPresent());

        reactor.adapter.JdkFlowAdapter.flowPublisherToFlux(gateway.stream(request, BROKEN_OBSERVERS.get(broken))).blockLast();
        assertThat(gateway.lastCall().attempts()).extracting(Attempt::outcome).containsExactly(FAILED_OVER, SERVED);
        assertThat(gateway.lastCall().attempts()).allSatisfy(attempt -> assertThat(attempt.interaction()).isPresent());
    }

    @Test
    void anEmbeddingIsPricedFromACostModelThatHasOnlyItsInputPrice() {
        CostModelPort inputOnly = new CostModelPort() {
            @Override
            public Optional<ModelPricing> pricingFor(String provider, String model) {
                return Optional.empty();
            }

            @Override
            public Optional<ModelPricing> inputOnlyPricingFor(String provider, String model) {
                return Optional.of(new ModelPricing(provider, model, BigDecimal.TEN, BigDecimal.ZERO));
            }
        };
        AetherTestGateway gateway = AetherTestGateway.builder().providers(MockLlm.named("primary").embeds(4))
                .price("another", "model", "1", "1").costModel(inputOnly).build();

        gateway.embed("embed-small", "hello", "world");

        assertThat(gateway.lastCall().estimatedCostUsd().orElseThrow()).isEqualByComparingTo("0.00002");
    }
}
