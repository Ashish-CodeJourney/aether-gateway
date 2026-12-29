package com.aether.gateway.testkit.junit;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;

/** The configure method replaces the annotation's setting, and works when the tests of a class share one instance. */
@AetherTest(maxRetriesPerProvider = 2)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ConfiguredGatewayWithParametersTest {

    @AetherConfigure
    void oneRetryInsteadOfTwo(AetherTestGateway.Builder gateway) {
        gateway.maxRetriesPerProvider(1);
    }

    @BeforeEach
    void script(@AetherMock("primary") MockLlm primary, @AetherMock("fallback") MockLlm fallback) {
        primary.alwaysFails(Failure.serviceUnavailable());
        fallback.alwaysReplies("ok");
    }

    @Test
    void oneTest(AetherTestGateway gateway) {
        gateway.chat("gpt-4o", "hello");

        assertThatAether(gateway).attempted("primary", "primary", "fallback");
    }

    @Test
    void anotherTestHasItsOwnGateway(AetherTestGateway gateway) {
        gateway.chat("gpt-4o", "hello");

        assertThatAether(gateway).attempted("primary", "primary", "fallback");
    }
}
