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
