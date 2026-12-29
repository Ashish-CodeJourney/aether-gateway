package com.aether.gateway.testkit.guide;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.junit.AetherTest;
import org.junit.jupiter.api.Test;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;

@AetherTest(providers = {"openai", "anthropic", "local"}, maxRetriesPerProvider = 1)
class RoutingTest {

    AetherTestGateway gateway;
    @AetherMock("openai") MockLlm openai;
    @AetherMock("anthropic") MockLlm anthropic;

    @Test
    void aProviderIsTriedAgainBeforeTheNextOne() {
        openai.alwaysFails(Failure.serviceUnavailable());
        anthropic.alwaysReplies("Hello");

        gateway.chat("gpt-4o", "Hi");

        assertThatAether(gateway).attempted("openai", "openai", "anthropic");
    }
}
