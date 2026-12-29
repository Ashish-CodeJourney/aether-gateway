package com.aether.gateway.springai;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** What Spring AI's metadata and errors say about attempts is what the gateway's own record of the call says. */
class AetherAttemptMetadataTest {

    private enum Scenario {
        SERVED_FIRST_TRY(1, "primary"),
        FAILED_OVER(3, "primary", "fallback"),
        CIRCUIT_OPEN(1, "primary", "fallback"),
        EVERY_PROVIDER_FAILED(4, "primary", "fallback"),
        EVERY_CIRCUIT_OPEN(0, "primary", "fallback");

        private final int attempts;
        private final List<String> chain;

        Scenario(int attempts, String... chain) {
            this.attempts = attempts;
            this.chain = List.of(chain);
        }

        private AetherTestGateway gateway() {
            MockLlm primary = MockLlm.named("primary");
            MockLlm fallback = MockLlm.named("fallback");
            boolean primaryFails = this == FAILED_OVER || this == EVERY_PROVIDER_FAILED;
            if (primaryFails) {
                primary.alwaysFails(Failure.serverError());
            } else {
                primary.alwaysReplies("hi");
            }
            if (this == EVERY_PROVIDER_FAILED) {
                fallback.alwaysFails(Failure.serverError());
            } else {
                fallback.alwaysReplies("hi");
            }
            AetherTestGateway gateway = AetherTestGateway.builder().providers(primary, fallback)
                    .route(Gateways.ROUTE, "primary", "fallback").maxRetriesPerProvider(1).build();
            if (this == CIRCUIT_OPEN || this == EVERY_CIRCUIT_OPEN) {
                gateway.openCircuit("primary");
            }
            if (this == EVERY_CIRCUIT_OPEN) {
                gateway.openCircuit("fallback");
            }
            return gateway;
        }

        private boolean fails() {
            return this == EVERY_PROVIDER_FAILED || this == EVERY_CIRCUIT_OPEN;
        }
    }

    @ParameterizedTest
    @EnumSource(Scenario.class)
    void aCall(Scenario scenario) {
        assertSameAsTheGatewaysRecord(scenario, false);
    }

    @ParameterizedTest
    @EnumSource(Scenario.class)
    void aStream(Scenario scenario) {
        assertSameAsTheGatewaysRecord(scenario, true);
    }

    private static void assertSameAsTheGatewaysRecord(Scenario scenario, boolean streamed) {
        AetherTestGateway gateway = scenario.gateway();
        AetherChatModel model = Gateways.chatModelOn(gateway);

        if (scenario.fails()) {
            Throwable failure = catchThrowable(() -> call(model, streamed));
            var error = failure instanceof AetherTransientAiException transientFailure
                    ? transientFailure.error() : ((AetherNonTransientAiException) failure).error();
            assertThat(error.upstreamAttempts()).isEqualTo(scenario.attempts);
            assertThat(error.failoverChain()).isEqualTo(scenario.chain);
        } else {
            ChatResponse response = call(model, streamed);
            assertThat((Object) response.getMetadata().get(AetherMetadata.ATTEMPTS)).isEqualTo(scenario.attempts);
            assertThat((Object) response.getMetadata().get(AetherMetadata.FAILOVER_CHAIN)).isEqualTo(scenario.chain);
        }
        assertThat(gateway.lastCall().upstreamAttempts()).isEqualTo(scenario.attempts);
        assertThat(gateway.lastCall().failoverChain()).isEqualTo(scenario.chain);
    }

    private static ChatResponse call(AetherChatModel model, boolean streamed) {
        return streamed ? model.stream(new Prompt("hi")).blockLast(Duration.ofSeconds(5)) : model.call(new Prompt("hi"));
    }
}
