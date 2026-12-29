package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ApiKeyContext;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What an application sees of the less usual provider failures, routed as in production. */
class FailureEdgeCasesTest {

    private final MockLlm primary = MockLlm.named("primary");
    private final MockLlm fallback = MockLlm.named("fallback").alwaysReplies("from the fallback");
    private final AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);

    @Test
    void aProviderThatRefusesTheGatewaysKeyIsPassedOverWithoutASecondTry() {
        primary.alwaysFails(Failure.credentialsRefused());

        assertThat(gateway.chat("chat", "hi").text()).isEqualTo("from the fallback");
        assertThat(primary.requests()).hasSize(1);
    }

    @Test
    void blockedContentIsNotTakenToAnotherProvider() {
        primary.alwaysFails(Failure.contentFiltered("violence"));

        ChatResult result = gateway.chat("chat", "hi");

        assertThat(result.error()).hasValueSatisfying(error -> {
            assertThat(error.errorCode()).isEqualTo("content_filtered");
            assertThat(error.message()).contains("violence");
        });
        assertThat(fallback.requests()).isEmpty();
    }

    @Test
    void anErrorObjectFailsOverOnlyBeforeTheFirstChunk() {
        primary.alwaysReplies(Reply.text("one two three").streamedAs(Streaming.byWord().failAfter(0, Failure.errorInStream(503))));
        assertThat(gateway.stream("chat", "hi").text()).isEqualTo("from the fallback");

        primary.reset().alwaysReplies(Reply.text("one two three").streamedAs(Streaming.byWord().failAfter(1, Failure.errorInStream(503))));
        assertThat(gateway.stream("chat", "hi").error()).isPresent();
    }

    @Test
    void anHttpStatusStillCannotHappenInsideAStreamAndTheMessageNamesWhatCan() {
        assertThatThrownBy(() -> Streaming.byWord().failAfter(1, Failure.serverError()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Failure.errorInStream");
    }

    @Test
    void theUsageAProviderReportsForAnAnswerItBlockedIsChargedAsTheGatewayDoes() {
        Failure blocked = Failure.contentFiltered("violence").reportingUsage(80, 40);

        assertThat(tokensChargedFor(new MockAnswer(blocked, false))).isEqualTo(120);
        assertThat(tokensChargedFor(new MockAnswer(blocked, true))).isEqualTo(120);
    }

    @Test
    void anAnswerBlockedBeforeItStartedCostsNothingWhenNoUsageIsReported() {
        assertThat(tokensChargedFor(new MockAnswer(Failure.contentFiltered(), false))).isZero();
        assertThat(tokensChargedFor(new MockAnswer(Failure.contentFiltered(), true))).isZero();
    }

    @Test
    void onlyABlockedAnswerCanReportUsage() {
        assertThatThrownBy(() -> Failure.serverError().reportingUsage(1, 1)).isInstanceOf(IllegalStateException.class);
    }

    /** As the gateway does: nothing for a stream its reader left before the first chunk, the estimate for one left later. */
    @Test
    void aStreamGivenUpBeforeItsFirstChunkCostsTheKeyNothing() {
        assertThat(tokensChargedForAStreamCancelledAfter(0)).isZero();
        assertThat(tokensChargedForAStreamCancelledAfter(1)).isPositive();
    }

    /** Each subscription reserves and settles on its own: one given up at once adds nothing to one read to its end. */
    @Test
    void eachSubscriptionOfAStreamIsSettledOnItsOwn() {
        TestQuota quota = TestQuota.enforcingBudgets();
        var stream = streamingWith(quota).stream(Requests.user("hi"));
        assertThat(quota.usedTokens("key")).as("not subscribed to").isZero();

        subscribeAndCancelAfter(0, stream);
        assertThat(quota.usedTokens("key")).as("given up at once").isZero();
        StreamResult.of(stream);
        long once = quota.usedTokens("key");
        StreamResult.of(stream);

        assertThat(once).isPositive();
        assertThat(quota.usedTokens("key")).isEqualTo(2 * once);
    }

    private static AetherTestGateway streamingWith(TestQuota quota) {
        return AetherTestGateway.builder()
                .provider(MockLlm.named("only").alwaysReplies("several words to stream"))
                .quota(quota)
                .apiKey(new ApiKeyContext("key", 100, 10, 1_000_000L))
                .build();
    }

    private static long tokensChargedForAStreamCancelledAfter(int chunks) {
        TestQuota quota = TestQuota.enforcingBudgets();
        subscribeAndCancelAfter(chunks, streamingWith(quota).stream(Requests.user("hi")));
        return quota.usedTokens("key");
    }

    private static void subscribeAndCancelAfter(
            int chunks, java.util.concurrent.Flow.Publisher<com.aether.gateway.core.domain.ProviderResponse.StreamChunk> stream) {
        stream.subscribe(new java.util.concurrent.Flow.Subscriber<>() {
            private java.util.concurrent.Flow.Subscription subscription;

            @Override
            public void onSubscribe(java.util.concurrent.Flow.Subscription given) {
                subscription = given;
                if (chunks == 0) {
                    given.cancel();
                } else {
                    given.request(chunks);
                }
            }

            @Override
            public void onNext(com.aether.gateway.core.domain.ProviderResponse.StreamChunk chunk) {
                subscription.cancel();
            }

            @Override
            public void onError(Throwable failure) {
            }

            @Override
            public void onComplete() {
            }
        });
    }

    private record MockAnswer(Failure failure, boolean streamed) {
    }

    private static long tokensChargedFor(MockAnswer answer) {
        TestQuota quota = TestQuota.enforcingBudgets();
        ApiKeyContext key = new ApiKeyContext("key", 100, 10, 1_000_000L);
        AetherTestGateway gateway = AetherTestGateway.builder()
                .provider(MockLlm.named("only").alwaysFails(answer.failure()))
                .quota(quota)
                .apiKey(key)
                .build();
        if (answer.streamed()) {
            gateway.stream("m", "hi");
        } else {
            gateway.chat("m", "hi");
        }
        return quota.usedTokens("key");
    }
}
