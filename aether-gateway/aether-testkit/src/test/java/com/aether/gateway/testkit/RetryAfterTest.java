package com.aether.gateway.testkit;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static com.aether.gateway.testkit.RequestMatchers.anyRequest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What an application sees when a provider says how long to wait, on the virtual clock. */
class RetryAfterTest {

    private static final Duration THREE_SECONDS = Duration.ofSeconds(3);

    private static MockLlm busyOnce(Duration wait) {
        MockLlm primary = MockLlm.named("primary");
        primary.when(anyRequest()).thenFail(Failure.rateLimited(wait)).thenReply("back again");
        return primary;
    }

    @Test
    void aRetryOnTheSameProviderWaitsAsLongAsItAskedWithoutTheTestSleeping() {
        AetherTestGateway gateway = AetherTestGateway.builder().provider(busyOnce(THREE_SECONDS)).maxRetriesPerProvider(1).build();

        assertThat(gateway.chat("gpt-4o", "hello").text()).isEqualTo("back again");
        assertThat(gateway.clock().elapsed()).isEqualTo(THREE_SECONDS);
    }

    @Test
    void aStreamAndAnEmbeddingWaitToo() {
        AetherTestGateway streaming = AetherTestGateway.builder().provider(busyOnce(THREE_SECONDS)).maxRetriesPerProvider(1).build();
        assertThat(streaming.stream("gpt-4o", "hello").text()).isEqualTo("back again");
        assertThat(streaming.clock().elapsed()).isEqualTo(THREE_SECONDS);

        MockLlm embeddings = MockLlm.named("primary").embeddingsFail(Failure.rateLimited(THREE_SECONDS));
        AetherTestGateway embedding = AetherTestGateway.builder().provider(embeddings).maxRetriesPerProvider(1).build();
        embedding.embed("text-embedding-3-small", "hello");
        assertThat(embedding.clock().elapsed()).isEqualTo(THREE_SECONDS);
        assertThat(embedding.lastCall().attempts()).extracting(attempt -> attempt.retryAfter().orElseThrow())
                .containsExactly(THREE_SECONDS, THREE_SECONDS);
    }

    @Test
    void theNextRequestLeavesTheProviderAloneUntilTheWaitIsOver() {
        AetherTestGateway gateway = AetherTestGateway.of(busyOnce(THREE_SECONDS), MockLlm.named("fallback").alwaysReplies("from the fallback"));

        gateway.chat("gpt-4o", "first");
        gateway.clock().advance(Duration.ofSeconds(1));
        assertThat(gateway.chat("gpt-4o", "second").text()).isEqualTo("from the fallback");

        Attempt passedOver = gateway.lastCall().attempts().get(0);
        assertThat(passedOver.errorType()).contains("waiting_retry_after");
        assertThat(passedOver.retryAfter()).contains(Duration.ofSeconds(2));
        assertThat(passedOver.interaction()).isEmpty();

        gateway.clock().advance(Duration.ofSeconds(2));
        assertThat(gateway.chat("gpt-4o", "third").text()).isEqualTo("back again");
    }

    @Test
    void anEmbeddingsCallShowsTheProviderItPassedOverToo() {
        MockLlm primary = MockLlm.named("primary").embeddingsFail(Failure.rateLimited(THREE_SECONDS));
        AetherTestGateway gateway = AetherTestGateway.of(primary, MockLlm.named("fallback").embeds(4));
        gateway.embed("text-embedding-3-small", "first");

        gateway.embed("text-embedding-3-small", "second");

        assertThat(gateway.lastCall().attempts()).extracting(Attempt::provider).containsExactly("primary", "fallback");
        assertThat(gateway.lastCall().attempts().get(0).errorType()).contains("waiting_retry_after");
        assertThat(gateway.lastCall().attempts().get(0).retryAfter()).contains(THREE_SECONDS);
        assertThat(gateway.lastCall().attempts().get(0).interaction()).isEmpty();
    }

    @Test
    void aProviderThatAsksForAWaitDoesNotHoldUpACallAnotherCanServe() {
        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(busyOnce(THREE_SECONDS), MockLlm.named("fallback").alwaysReplies("from the fallback")).maxRetriesPerProvider(1).build();

        assertThat(gateway.chat("gpt-4o", "hello").text()).isEqualTo("from the fallback");
        assertThat(gateway.clock().elapsed()).isZero();
    }

    @Test
    void theErrorOfACallNobodyCouldServeCarriesTheShortestWait() {
        AetherTestGateway gateway = AetherTestGateway.of(
                MockLlm.named("primary").alwaysFails(Failure.rateLimited(Duration.ofSeconds(9))),
                MockLlm.named("fallback").alwaysFails(Failure.serviceUnavailable().retryAfter(THREE_SECONDS)));

        assertThat(List.of(gateway.chat("gpt-4o", "hello").error().orElseThrow().retryAfter().orElseThrow())).containsExactly(THREE_SECONDS);
    }

    @Test
    void theLongestWaitHonouredCanBeSetAndZeroTurnsWaitingOff() {
        AetherTestGateway impatient = AetherTestGateway.builder().provider(busyOnce(THREE_SECONDS))
                .maxRetriesPerProvider(1).maxRetryAfterWait(Duration.ZERO).build();

        assertThat(impatient.chat("gpt-4o", "hello").succeeded()).isFalse();
        assertThat(impatient.clock().elapsed()).isZero();
        assertThat(impatient.chat("gpt-4o", "again").text()).isEqualTo("back again");
        assertThatThrownBy(() -> AetherTestGateway.builder().maxRetryAfterWait(Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void closingACircuitAlsoForgetsTheWaitItsProviderAskedFor() {
        MockLlm primary = busyOnce(THREE_SECONDS);
        AetherTestGateway gateway = AetherTestGateway.of(primary, MockLlm.named("fallback").alwaysReplies("from the fallback"));
        gateway.chat("gpt-4o", "first");

        gateway.closeCircuit("primary");

        assertThat(gateway.chat("gpt-4o", "second").text()).isEqualTo("back again");
        assertThat(gateway.clock().elapsed()).isZero();
    }

    @Test
    void aGatewaySharedByTestsCanForgetAllThatEarlierCallsLeftBehind() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.rateLimited(THREE_SECONDS)).embeddingsFail(Failure.rateLimited(THREE_SECONDS));
        MockLlm fallback = MockLlm.named("fallback").alwaysReplies("from the fallback").embeds(4);
        AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);
        gateway.chat("gpt-4o", "first");
        gateway.embed("text-embedding-3-small", "first");
        gateway.openCircuit("fallback");

        gateway.forgetFailures();
        gateway.chat("gpt-4o", "second");
        gateway.embed("text-embedding-3-small", "second");

        assertThat(primary.callCount()).isEqualTo(2);
        assertThat(primary.embeddingRequests()).hasSize(2);
        assertThat(fallback.callCount()).isEqualTo(2);
    }
}
