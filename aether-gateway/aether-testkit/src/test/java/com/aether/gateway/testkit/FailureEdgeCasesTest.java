package com.aether.gateway.testkit;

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
}
