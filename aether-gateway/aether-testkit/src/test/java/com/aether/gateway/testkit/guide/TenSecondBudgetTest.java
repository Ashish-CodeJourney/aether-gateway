package com.aether.gateway.testkit.guide;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.junit.AetherConfigure;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.junit.AetherTest;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;

@AetherTest
class TenSecondBudgetTest {

    AetherTestGateway gateway;
    @AetherMock("primary") MockLlm primary;
    @AetherMock("fallback") MockLlm fallback;

    @AetherConfigure
    void tenSecondsForEachCall(AetherTestGateway.Builder gateway) {
        gateway.timeoutBudget(Duration.ofSeconds(10)).route("support", "primary", "fallback");
    }

    @Test
    void aTimeoutThatUsesUpTheBudgetIsNotFailedOver() {
        primary.alwaysFails(Failure.timeout(Duration.ofSeconds(30)));
        fallback.alwaysReplies("never asked");

        gateway.chat("support", "Hi");

        assertThatAether(gateway).attempted("primary");
    }
}
