package com.aether.gateway.testkit;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What the assertions say about a provider that was passed over, the same for a streamed call as for any other. */
class PassedOverProviderAssertionsTest {

    private static AetherTestGateway gateway(Failure primaryFails) {
        MockLlm primary = MockLlm.named("primary");
        if (primaryFails == null) {
            primary.alwaysReplies("hi");
        } else {
            primary.alwaysFails(primaryFails);
        }
        return AetherTestGateway.builder()
                .providers(primary, MockLlm.named("fallback").alwaysReplies("hi"), MockLlm.named("third").alwaysReplies("hi"))
                .route("two", "primary", "fallback")
                .route("three", "primary", "fallback", "third")
                .build();
    }

    private static void send(AetherTestGateway gateway, String route, boolean streamed) {
        if (streamed) {
            gateway.stream(route, "hi");
        } else {
            gateway.chat(route, "hi");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void noProviderCallWasMadeWhenEveryCircuitWasOpen(boolean streamed) {
        AetherTestGateway gateway = gateway(null);
        gateway.openCircuit("primary");
        gateway.openCircuit("fallback");

        send(gateway, "two", streamed);

        assertThatAether(gateway).madeNoProviderCalls().skippedOpenCircuit("primary").attempted("primary", "fallback");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCallThatReachedAProviderIsNotNoProviderCall(boolean streamed) {
        AetherTestGateway gateway = gateway(null);

        send(gateway, "two", streamed);

        assertThatThrownBy(() -> assertThatAether(gateway).madeNoProviderCalls())
                .hasMessageContaining("reach no provider, but it attempted [primary]");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aPassedOverProviderIsAmongThoseAttempted(boolean streamed) {
        AetherTestGateway gateway = gateway(null);
        gateway.openCircuit("primary");

        send(gateway, "two", streamed);

        assertThatAether(gateway).attempted("primary", "fallback").failedOverFrom("primary").to("fallback");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aFailoverGoesToTheProviderTurnedToAndToTheOneThenCalled(boolean streamed) {
        AetherTestGateway gateway = gateway(Failure.serverError());
        gateway.openCircuit("fallback");

        send(gateway, "three", streamed);

        assertThatAether(gateway).failedOverFrom("primary").to("fallback");
        assertThatAether(gateway).failedOverFrom("primary").to("third");
        assertThatThrownBy(() -> assertThatAether(gateway).failedOverFrom("primary").to("primary"))
                .isInstanceOf(AssertionError.class);
    }
}
