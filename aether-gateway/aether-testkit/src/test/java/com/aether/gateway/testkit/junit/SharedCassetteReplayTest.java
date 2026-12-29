package com.aether.gateway.testkit.junit;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.cassette.CassetteSession;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** A replay test on a cassette with a name of its own, checked in under src/test/resources. */
class SharedCassetteReplayTest {

    @Test
    @AetherReplay(cassette = "sample/order-lookup")
    void aNamedCassetteCanBeSharedAndItsUnusedInteractionsInspected(AetherTestGateway gateway, CassetteSession session) {
        gateway.chat("gpt-4o", "Cancel order 42");

        assertThat(session.name()).isEqualTo("sample/order-lookup");
        assertThat(session.unusedInteractions()).hasSize(2);
    }
}
