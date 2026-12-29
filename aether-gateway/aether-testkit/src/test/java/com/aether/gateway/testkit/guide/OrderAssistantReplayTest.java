package com.aether.gateway.testkit.guide;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.junit.AetherReplay;
import org.junit.jupiter.api.Test;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

@AetherReplay(live = LiveModels.class)
class OrderAssistantReplayTest {

    @Test
    void cancelsAnOrderOnTheFallbackWhenThePrimaryIsDown(AetherTestGateway gateway) {
        String answer = gateway.chat("gpt-4o", "Cancel order 42").text();

        assertThat(answer).isEqualTo("Order 42 is cancelled.");
        assertThatAether(gateway).failedOverFrom("primary").to("fallback").madeNoExternalProviderCalls();
    }
}
