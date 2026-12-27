package com.example.support;

import static com.aether.gateway.testkit.RequestMatchers.request;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.UnmatchedRequestError;
import org.junit.jupiter.api.Test;

/**
 * A mock never invents an answer. This builds the gateway by hand because
 * under {@code @AetherTest} an unmatched request fails the test even when
 * the error is caught, which is the behaviour this test demonstrates.
 */
class UnscriptedQuestionTest {

    @Test
    void aQuestionNoRuleMatchesFailsWithTheRequestAndTheScriptedRules() {
        MockLlm primary = MockLlm.named("primary");
        primary.when(request().lastUserMessageContains("refund")).thenReply("Refund approved");

        try (AetherTestGateway gateway = AetherTestGateway.of(primary)) {
            assertThatThrownBy(() -> Assistants.assistantOn(gateway).answer("Do you deliver to Mars?"))
                    .isInstanceOf(UnmatchedRequestError.class)
                    .hasMessageContaining("no scripted rule matches")
                    .hasMessageContaining("Do you deliver to Mars?")
                    .hasMessageContaining("last user message contains \"refund\"");
        }
    }
}
