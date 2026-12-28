package com.aether.gateway.testkit.assertj;

import com.aether.gateway.providers.echo.EchoProviderAdapter;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AetherAssertionsTest {

    private static final String FAILOVER_ATTEMPTS = """
            Attempts:
              1. primary/gpt-4o -> failed over (provider_error)
              2. fallback/gpt-4o -> served""";

    private static AetherTestGateway failedOver() {
        AetherTestGateway gateway = AetherTestGateway.of(
                MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable()),
                MockLlm.named("fallback").alwaysReplies(Reply.text("Refund approved").usage(20, 8).after(Duration.ofMillis(2500))));
        gateway.chat("gpt-4o", "Can I get a refund?");
        return gateway;
    }

    private static AetherTestGateway allDown() {
        AetherTestGateway gateway = AetherTestGateway.of(
                MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable()),
                MockLlm.named("fallback").alwaysFails(Failure.rateLimited()));
        gateway.chat("gpt-4o", "hello");
        return gateway;
    }

    private static void assertFailsWith(ThrowingCallable assertion, String message) {
        assertThatThrownBy(assertion).isInstanceOf(AssertionError.class).hasMessage(message);
    }

    @Test
    void theAcceptanceScenarioPrimaryOutageServedByTheFallbackWithNoNetwork() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable());
        MockLlm fallback = MockLlm.named("fallback").alwaysReplies("Refund approved");
        AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);

        gateway.chat("gpt-4o", "Can I get a refund?");

        assertThatAether(gateway)
                .succeeded()
                .usedProvider("fallback")
                .attempted("primary", "fallback")
                .failedOverFrom("primary").to("fallback")
                .madeNoExternalProviderCalls();
    }

    @Test
    void passingAssertionsChain() {
        assertThatCode(() -> assertThatAether(failedOver())
                .hasCallCount(1)
                .succeeded()
                .usedProvider("fallback")
                .attempted("primary", "fallback")
                .failedOverFrom("primary")
                .completedWithin(Duration.ofSeconds(3))
                .tokenUsage(20, 8)
                .totalTokens(28)
                .totalTokensAtMost(28)
                .madeNoExternalProviderCalls()).doesNotThrowAnyException();
    }

    @Test
    void usedProviderNamesTheProviderThatServedAndListsTheAttempts() {
        assertFailsWith(() -> assertThatAether(failedOver()).usedProvider("primary"),
                "Expected call #1 (chat gpt-4o) to be served by provider \"primary\", but it was served by \"fallback\".\n" + FAILOVER_ATTEMPTS);
    }

    @Test
    void usedProviderSaysWhenNoProviderServedTheCall() {
        assertFailsWith(() -> assertThatAether(allDown()).usedProvider("fallback"), """
                Expected call #1 (chat gpt-4o) to be served by provider "fallback", but no provider served it: it failed with no_healthy_provider.
                Attempts:
                  1. primary/gpt-4o -> failed over (provider_error)
                  2. fallback/gpt-4o -> failed (provider_error)""");
    }

    @Test
    void attemptedComparesEveryAttemptInOrder() {
        assertFailsWith(() -> assertThatAether(failedOver()).attempted("fallback", "primary"),
                "Expected call #1 (chat gpt-4o) to attempt providers [fallback, primary] in that order, but it attempted [primary, fallback].\n"
                        + FAILOVER_ATTEMPTS);
    }

    @Test
    void failedOverFromFailsWhenTheProviderServedTheCall() {
        AetherTestGateway gateway = AetherTestGateway.of(MockLlm.named("primary").alwaysReplies("hi"), MockLlm.named("fallback"));
        gateway.chat("gpt-4o", "hello");

        assertFailsWith(() -> assertThatAether(gateway).failedOverFrom("primary"), """
                Expected call #1 (chat gpt-4o) to fail over from provider "primary", but it did not.
                Attempts:
                  1. primary/gpt-4o -> served""");
    }

    @Test
    void failedOverFromFailsWhenTheChainEndedOnThatProvider() {
        assertFailsWith(() -> assertThatAether(allDown()).failedOverFrom("fallback"), """
                Expected call #1 (chat gpt-4o) to fail over from provider "fallback", but it did not.
                Attempts:
                  1. primary/gpt-4o -> failed over (provider_error)
                  2. fallback/gpt-4o -> failed (provider_error)""");
    }

    @Test
    void failedOverToNamesTheProviderTheRouterActuallyMovedTo() {
        AetherTestGateway gateway = AetherTestGateway.of(
                MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable()),
                MockLlm.named("backup").alwaysReplies("hi"),
                MockLlm.named("fallback").alwaysReplies("unused"));
        gateway.chat("gpt-4o", "hello");

        assertFailsWith(() -> assertThatAether(gateway).failedOverFrom("primary").to("fallback"), """
                Expected call #1 (chat gpt-4o) to fail over from provider "primary" to "fallback", but it failed over to "backup".
                Attempts:
                  1. primary/gpt-4o -> failed over (provider_error)
                  2. backup/gpt-4o -> served""");
    }

    @Test
    void aRetryOfTheSameProviderIsNotAFailover() {
        MockLlm primary = MockLlm.named("primary");
        primary.when(request -> true).thenFail(Failure.rateLimited()).thenReply("hi");
        AetherTestGateway gateway = AetherTestGateway.builder().provider(primary).maxRetriesPerProvider(1).build();
        gateway.chat("gpt-4o", "hello");

        assertThatAether(gateway).attempted("primary", "primary").usedProvider("primary");
        assertFailsWith(() -> assertThatAether(gateway).failedOverFrom("primary"), """
                Expected call #1 (chat gpt-4o) to fail over from provider "primary", but it did not.
                Attempts:
                  1. primary/gpt-4o -> failed over (provider_error)
                  2. primary/gpt-4o -> served""");
    }

    @Test
    void madeNoExternalProviderCallsListsEveryCallThatReachedANonMockAdapter() {
        AetherTestGateway gateway = AetherTestGateway.of(
                MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable()), new EchoProviderAdapter("echo"));
        gateway.chat("gpt-4o", "hello");
        gateway.stream("gpt-4o", "again");

        assertFailsWith(() -> assertThatAether(gateway).madeNoExternalProviderCalls(), """
                Expected every provider call to go to a TestKit MockLlm, but 2 reached an adapter that is not one:
                  chat to "echo" (model gpt-4o)
                  stream to "echo" (model gpt-4o)""");
    }

    @Test
    void madeNoProviderCallsFailsWhenAProviderWasReached() {
        AetherTestGateway rejected = AetherTestGateway.builder().provider(MockLlm.named("primary")).monthlyTokenBudget(0).build();
        rejected.chat("gpt-4o", "hello");

        assertThatAether(rejected).failedWith("budget_exceeded").madeNoProviderCalls();
        assertFailsWith(() -> assertThatAether(failedOver()).madeNoProviderCalls(),
                "Expected call #1 (chat gpt-4o) to reach no provider, but it attempted [primary, fallback].\n" + FAILOVER_ATTEMPTS);
    }

    @Test
    void completedWithinMeasuresTheVirtualClock() {
        assertFailsWith(() -> assertThatAether(failedOver()).completedWithin(Duration.ofSeconds(1)),
                "Expected call #1 (chat gpt-4o) to complete within 1s on the virtual clock, but it took 2500ms.");
    }

    @Test
    void completedWithinFailsForACallThatDidNotComplete() {
        assertFailsWith(() -> assertThatAether(allDown()).completedWithin(Duration.ofSeconds(1)), """
                Expected call #1 (chat gpt-4o) to complete within 1s on the virtual clock, but it failed with no_healthy_provider.
                Attempts:
                  1. primary/gpt-4o -> failed over (provider_error)
                  2. fallback/gpt-4o -> failed (provider_error)""");
    }

    @Test
    void tokenAssertionsSayWhatWasUsed() {
        assertFailsWith(() -> assertThatAether(failedOver()).tokenUsage(12, 4),
                "Expected call #1 (chat gpt-4o) to use 12 prompt and 4 completion tokens, but it used 20 prompt and 8 completion tokens.");
        assertFailsWith(() -> assertThatAether(failedOver()).totalTokens(30),
                "Expected call #1 (chat gpt-4o) to use 30 tokens in total, but it used 28.");
        assertFailsWith(() -> assertThatAether(failedOver()).totalTokensAtMost(10),
                "Expected call #1 (chat gpt-4o) to use at most 10 tokens in total, but it used 28.");
    }

    @Test
    void succeededAndFailedWithSayHowTheCallEnded() {
        assertFailsWith(() -> assertThatAether(allDown()).succeeded(), """
                Expected call #1 (chat gpt-4o) to succeed, but it failed with no_healthy_provider.
                Attempts:
                  1. primary/gpt-4o -> failed over (provider_error)
                  2. fallback/gpt-4o -> failed (provider_error)""");
        assertThatAether(allDown()).failedWith("no_healthy_provider");
        assertFailsWith(() -> assertThatAether(failedOver()).failedWith("no_healthy_provider"),
                "Expected call #1 (chat gpt-4o) to fail with no_healthy_provider, but it succeeded.\n" + FAILOVER_ATTEMPTS);
        assertFailsWith(() -> assertThatAether(allDown()).failedWith("budget_exceeded"), """
                Expected call #1 (chat gpt-4o) to fail with budget_exceeded, but it failed with no_healthy_provider.
                Attempts:
                  1. primary/gpt-4o -> failed over (provider_error)
                  2. fallback/gpt-4o -> failed (provider_error)""");
    }

    @Test
    void skippedOpenCircuitChecksTheRouterDidNotCallTheProvider() {
        AetherTestGateway gateway = AetherTestGateway.of(MockLlm.named("primary").alwaysReplies("unused"), MockLlm.named("fallback").alwaysReplies("hi"));
        gateway.openCircuit("primary");
        gateway.chat("gpt-4o", "hello");

        assertThatAether(gateway).skippedOpenCircuit("primary").usedProvider("fallback");
        assertFailsWith(() -> assertThatAether(gateway).skippedOpenCircuit("fallback"), """
                Expected call #1 (chat gpt-4o) to skip provider "fallback" because its circuit was open, but it did not.
                Attempts:
                  1. primary/gpt-4o -> failed over (circuit_open)
                  2. fallback/gpt-4o -> served""");
    }

    @Test
    void aProviderThatAskedToBeLeftAloneIsAssertedWithTheWaitItAskedFor() {
        AetherTestGateway gateway = AetherTestGateway.of(
                MockLlm.named("primary").alwaysFails(Failure.rateLimited(Duration.ofSeconds(7))),
                MockLlm.named("fallback").alwaysReplies("hi"));
        gateway.chat("gpt-4o", "hello");

        assertThatAether(gateway).askedToWait("primary", Duration.ofSeconds(7)).usedProvider("fallback");
        assertFailsWith(() -> assertThatAether(gateway).askedToWait("primary", Duration.ofSeconds(3)), """
                Expected provider "primary" to ask call #1 (chat gpt-4o) to wait 3s, but it asked for 7s.
                Attempts:
                  1. primary/gpt-4o -> failed over (provider_error, retry after 7s)
                  2. fallback/gpt-4o -> served""");
        assertFailsWith(() -> assertThatAether(gateway).askedToWait("fallback", Duration.ofSeconds(7)), """
                Expected provider "fallback" to ask call #1 (chat gpt-4o) to wait 7s, but it asked for no wait.
                Attempts:
                  1. primary/gpt-4o -> failed over (provider_error, retry after 7s)
                  2. fallback/gpt-4o -> served""");
    }

    @Test
    void estimatedCostNeedsAPrice() {
        AetherTestGateway priced = AetherTestGateway.builder()
                .provider(MockLlm.named("primary").alwaysReplies(Reply.text("hi").usage(1_000, 500)))
                .price("primary", "gpt-4o", "2.50", "10.00")
                .build();
        priced.chat("gpt-4o", "hello");

        assertThatAether(priced).estimatedCostAtMost("0.0075");
        assertFailsWith(() -> assertThatAether(priced).estimatedCostAtMost("0.001"),
                "Expected call #1 (chat gpt-4o) to cost at most $0.001, but its estimated cost was $0.0075.");
        assertFailsWith(() -> assertThatAether(failedOver()).estimatedCostAtMost("1"),
                "Expected call #1 (chat gpt-4o) to cost at most $1, but it has no estimated cost: "
                        + "the gateway has no price for provider \"fallback\". Add one with builder().price(...).");
    }

    @Test
    void assertionsLookAtTheLastCallUnlessAnotherIsChosen() {
        AetherTestGateway gateway = AetherTestGateway.of(MockLlm.named("primary").alwaysReplies("hi"));
        gateway.chat("gpt-4o", "first");
        gateway.stream("gpt-4o-mini", "second");

        assertThatAether(gateway).hasCallCount(2).forCall(1).usedProvider("primary");
        assertFailsWith(() -> assertThatAether(gateway).usedProvider("fallback"), """
                Expected call #2 (stream gpt-4o-mini) to be served by provider "fallback", but it was served by "primary".
                Attempts:
                  1. primary/gpt-4o-mini -> served""");
        assertFailsWith(() -> assertThatAether(gateway).forCall(1).usedProvider("fallback"), """
                Expected call #1 (chat gpt-4o) to be served by provider "fallback", but it was served by "primary".
                Attempts:
                  1. primary/gpt-4o -> served""");
        assertFailsWith(() -> assertThatAether(gateway).forCall(3),
                "Expected the gateway to have handled call #3, but it has handled 2 calls.");
        assertFailsWith(() -> assertThatAether(gateway).hasCallCount(1),
                "Expected the gateway to have handled 1 call, but it has handled 2 calls.");
    }

    @Test
    void anAssertionAboutACallFailsWhenNoCallWasMade() {
        AetherTestGateway gateway = AetherTestGateway.of(MockLlm.named("primary").alwaysReplies("hi"));

        assertFailsWith(() -> assertThatAether(gateway).usedProvider("primary"),
                "Expected the gateway to have handled a call, but none has gone through it.");
        assertThatAether(gateway).hasCallCount(0).madeNoExternalProviderCalls();
    }

    @Test
    void aNullGatewayFailsLikeAnyAssertJAssertion() {
        assertThatThrownBy(() -> assertThatAether(null).succeeded())
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Expecting actual not to be null");
    }
}
