package com.aether.gateway.testkit.junit;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.CircuitSettings;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

/** A test class sets up the gateway the extension creates, and keeps injection and clean-up. */
@AetherTest
class ConfiguredGatewayTest {

    AetherTestGateway gateway;
    @AetherMock("primary")
    MockLlm primary;
    @AetherMock("fallback")
    MockLlm fallback;

    @AetherConfigure
    void tenSecondsForEachCallAndAPricedRoute(AetherTestGateway.Builder builder) {
        builder.timeoutBudget(Duration.ofSeconds(10))
                .route(new RouteConfig("support", List.of(new ChainMember("primary", "gpt-5-mini", null), new ChainMember("fallback", "claude-haiku-5-5", null))))
                .price("fallback", "claude-haiku-5-5", "1.00", "5.00");
    }

    @Test
    void theBudgetIsTheOneSet() {
        primary.alwaysFails(Failure.timeout(Duration.ofSeconds(11)));
        fallback.alwaysReplies("never asked");

        assertThat(gateway.chat("support", "hello").error().orElseThrow().errorCode()).isEqualTo("provider_timeout");
        assertThat(fallback.callCount()).isZero();
    }

    @Test
    void theRouteAndPriceAreTheOnesSet() {
        primary.alwaysFails(Failure.serviceUnavailable());
        fallback.alwaysReplies(Reply.text("hello").usage(1_000_000, 0));

        assertThat(gateway.chat("support", "hello").servedModel()).contains("claude-haiku-5-5");
        assertThat(gateway.lastCall().estimatedCostUsd().orElseThrow()).isEqualByComparingTo("1.00");
        assertThat(gateway.chat("another", "hello").error().orElseThrow().errorCode()).isEqualTo("unknown_route");
    }

    @Nested
    class InANestedClass {

        @AetherConfigure
        void theCircuitOpensAtOnceAndASpareIsAdded(AetherTestGateway.Builder builder) {
            builder.circuitBreaker(CircuitSettings.opensAfter(1)).provider(MockLlm.named("spare").alwaysReplies("from spare"))
                    .route("spared", "primary", "spare");
        }

        @Test
        void bothMethodsApplyAndAnAddedMockCanBeInjected(AetherTestGateway sameGateway, @AetherMock("spare") MockLlm spare) {
            primary.alwaysFails(Failure.timeout(Duration.ofSeconds(4)));

            assertThat(gateway.chat("spared", "one").text()).isEqualTo("from spare");
            gateway.chat("spared", "two");

            assertThat(sameGateway).isSameAs(gateway);
            assertThat(spare.callCount()).isEqualTo(2);
            assertThatAether(gateway).skippedOpenCircuit("primary");
            assertThat(gateway.chat("another", "hello").error().orElseThrow().errorCode()).isEqualTo("unknown_route");
        }
    }
}
