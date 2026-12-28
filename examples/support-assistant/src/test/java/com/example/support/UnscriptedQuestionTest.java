package com.example.support;

import static com.aether.gateway.testkit.RequestMatchers.request;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.UnmatchedRequestError;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.junit.AetherTest;
import org.junit.jupiter.api.Test;

/**
 * A mock never invents an answer. Under {@code @AetherTest} an unmatched
 * request fails the test even when the application catches the error, so
 * a test that means to send one says so.
 */
@AetherTest
class UnscriptedQuestionTest {

    @Test
    void aQuestionNoRuleMatchesFailsWithTheRequestAndTheScriptedRules(
            AetherTestGateway gateway, @AetherMock("primary") MockLlm primary) {
        primary.when(request().lastUserMessageContains("refund")).thenReply("Refund approved");
        gateway.expectUnmatchedRequests();

        assertThatThrownBy(() -> Assistants.assistantOn(gateway).answer("Do you deliver to Mars?"))
                .isInstanceOf(UnmatchedRequestError.class)
                .hasMessageContaining("no scripted rule matches")
                .hasMessageContaining("Do you deliver to Mars?")
                .hasMessageContaining("last user message contains \"refund\"");
    }
}
