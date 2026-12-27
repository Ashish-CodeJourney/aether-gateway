package com.aether.gateway.testkit.junit;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.cassette.CassetteSession;
import org.junit.jupiter.api.Test;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

/** The replay example of docs/guides/testkit.md, word for word, answered by the cassettes checked in under src/test/resources. */
@AetherReplay(live = LiveModels.class)
class OrderAssistantReplayTest {

    @Test
    void cancelsAnOrderOnTheFallbackWhenThePrimaryIsDown(AetherTestGateway gateway) {
        String answer = gateway.chat("gpt-4o", "Cancel order 42").text();

        assertThat(answer).isEqualTo("Order 42 is cancelled.");
        assertThatAether(gateway).failedOverFrom("primary").to("fallback").madeNoExternalProviderCalls();
    }

    @Test
    @AetherReplay(cassette = "sample/order-lookup", live = LiveModels.class)
    void aNamedCassetteCanBeSharedAndItsUnusedInteractionsInspected(AetherTestGateway gateway, CassetteSession session) {
        gateway.chat("gpt-4o", "Cancel order 42");

        assertThat(session.name()).isEqualTo("sample/order-lookup");
        assertThat(session.unusedInteractions()).hasSize(2);
    }
}
