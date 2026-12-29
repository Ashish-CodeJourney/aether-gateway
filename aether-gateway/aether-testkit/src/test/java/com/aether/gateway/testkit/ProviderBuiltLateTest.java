package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.router.routing.BuiltLate;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;

/** A provider of a routing file that could not be built at load, handed to the test gateway, is built by the first call. */
class ProviderBuiltLateTest {

    private record Told(List<String> failoverChain, Set<RequestParameter> ignored) {
    }

    private static AetherTestGateway gateway(MockLlm... others) {
        MockLlm late = MockLlm.named("late").ignores(RequestParameter.SEED).alwaysReplies("from late");
        AetherTestGateway.Builder builder = AetherTestGateway.builder().providers(BuiltLate.byItsFirstCall(late));
        return (others.length == 0 ? builder.route("smart", "late") : builder.providers(others).route("smart", "late", others[0].providerName())).build();
    }

    private static Told send(AetherTestGateway gateway, boolean streamed, boolean strict) {
        ChatCompletionRequest request = new ChatCompletionRequest("smart", List.of(new ChatMessage("user", "hi")), streamed)
                .withOptions(GenerationOptions.NONE.withSeed(7L).withStrict(strict));
        if (streamed) {
            Flow.Publisher<ProviderResponse.StreamChunk> stream = gateway.stream(request);
            StreamResult.of(stream);
            var attribution = AttributedStream.attributionOf(stream).orElseThrow();
            return new Told(attribution.failoverChain(), attribution.ignoredParameters());
        }
        return switch (gateway.complete(request)) {
            case ProviderResponse.Completion served -> new Told(served.failoverChain(), served.ignoredParameters());
            case ProviderResponse.ProviderError refused -> new Told(refused.failoverChain(), Set.of());
            case ProviderResponse.StreamChunk chunk -> throw new AssertionError(chunk);
        };
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theCallThatBuildsItReportsTheParameterThatWasDroppedAsTheNextOneDoes(boolean streamed) {
        AetherTestGateway gateway = gateway();

        assertThat(send(gateway, streamed, false).ignored()).as("the call that builds it").containsExactly(RequestParameter.SEED);
        assertThat(send(gateway, streamed, false).ignored()).as("the next").containsExactly(RequestParameter.SEED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aProviderAStrictCallMayNotBeSentToIsNotInTheFailoverChainOfTheLog(boolean streamed) {
        AetherTestGateway gateway = gateway(MockLlm.named("fallback").alwaysReplies("from fallback"));

        Told told = send(gateway, streamed, true);

        assertThat(told.failoverChain()).containsExactly("fallback");
        assertThat(gateway.lastCall().failoverChain()).isEqualTo(told.failoverChain());
        assertThat(gateway.lastCall().attemptedProviders()).as("the try is still in the log").containsExactly("late", "fallback");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aStrictCallThatIsRefusedHasAnEmptyFailoverChainInTheLog(boolean streamed) {
        AetherTestGateway gateway = gateway();

        assertThat(send(gateway, streamed, true).failoverChain()).isEmpty();
        assertThat(gateway.lastCall().errorCode()).contains("unsupported_parameter");
        assertThat(gateway.lastCall().failoverChain()).isEmpty();
    }
}
