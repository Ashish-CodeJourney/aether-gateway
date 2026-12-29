package com.aether.gateway.testkit.guide;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.junit.AetherTest;
import org.junit.jupiter.api.Test;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

@AetherTest
class RefundAssistantTest {

    @Test
    void answersFromTheFallbackWhenThePrimaryIsDown(
            AetherTestGateway gateway, @AetherMock("primary") MockLlm primary, @AetherMock("fallback") MockLlm fallback) {
        primary.alwaysFails(Failure.serviceUnavailable());
        fallback.alwaysReplies("Refund approved");

        String answer = gateway.chat("gpt-4o", "Can I get a refund?").text();

        assertThat(answer).isEqualTo("Refund approved");
        assertThatAether(gateway).failedOverFrom("primary").to("fallback").madeNoExternalProviderCalls();
    }
}
