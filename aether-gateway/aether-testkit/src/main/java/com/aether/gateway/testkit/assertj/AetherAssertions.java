package com.aether.gateway.testkit.assertj;

import com.aether.gateway.testkit.AetherTestGateway;

/** Entry point for AssertJ-style assertions on what went through a test gateway. Needs AssertJ on the test classpath. */
public final class AetherAssertions {

    private AetherAssertions() {
    }

    /**
     * Assertions on the gateway's most recent call; pick another with
     * {@link AetherGatewayAssert#forCall(int)}.
     */
    public static AetherGatewayAssert assertThatAether(AetherTestGateway gateway) {
        return new AetherGatewayAssert(gateway, 0);
    }
}
