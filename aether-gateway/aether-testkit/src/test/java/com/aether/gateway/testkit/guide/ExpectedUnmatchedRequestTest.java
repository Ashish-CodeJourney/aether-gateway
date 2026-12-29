package com.aether.gateway.testkit.guide;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.UnmatchedRequestError;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.junit.AetherTest;
import org.junit.jupiter.api.Test;

import static com.aether.gateway.testkit.RequestMatchers.request;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@AetherTest
class ExpectedUnmatchedRequestTest {

    @Test
    void aQuestionNobodyScriptedFailsLoudly(AetherTestGateway gateway, @AetherMock("primary") MockLlm primary) {
        primary.when(request().lastUserMessageContains("refund")).thenReply("Refund approved");
        gateway.expectUnmatchedRequests();

        assertThatThrownBy(() -> gateway.chat("gpt-4o", "Do you deliver to Mars?"))
                .isInstanceOf(UnmatchedRequestError.class)
                .hasMessageContaining("Do you deliver to Mars?");
    }
}
