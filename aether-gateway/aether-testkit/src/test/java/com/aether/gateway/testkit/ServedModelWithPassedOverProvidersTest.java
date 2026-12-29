package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.RouteConfig;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static com.aether.gateway.testkit.RequestMatchers.request;
import static org.assertj.core.api.Assertions.assertThat;

/** The model that served a call is still named when passed-over providers are among its attempts, and a provider has two. */
class ServedModelWithPassedOverProvidersTest {

    private static GatewayCall send(MockLlm primary, boolean openFallback, boolean streamed) {
        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(primary, MockLlm.named("fallback").alwaysReplies("hi"))
                .route(new RouteConfig("two-models", List.of(new ChainMember("primary", "model-a", null),
                        new ChainMember("fallback", "model-x", null), new ChainMember("primary", "model-b", null))))
                .build();
        if (openFallback) {
            gateway.openCircuit("fallback");
        }
        if (streamed) {
            gateway.stream("two-models", "hi");
        } else {
            gateway.chat("two-models", "hi");
        }
        return gateway.lastCall();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whenTheSecondModelOfAProviderServes(boolean streamed) {
        MockLlm primary = MockLlm.named("primary");
        primary.when(request().model("model-a")).thenFail(Failure.serverError());
        primary.when(request().model("model-b")).thenReply("hi");

        GatewayCall call = send(primary, true, streamed);

        assertThat(call.servedModel()).contains("model-b");
        assertThat(call.failoverChain()).containsExactly("primary", "fallback", "primary");
        assertThat(call.upstreamAttempts()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whenTheFirstModelOfAProviderServes(boolean streamed) {
        GatewayCall call = send(MockLlm.named("primary").alwaysReplies("hi"), true, streamed);

        assertThat(call.servedModel()).contains("model-a");
    }
}
