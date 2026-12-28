package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.RequestParameter;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** A mock can stand for a provider that lacks a parameter, and a test can read what the provider that answered ignored. */
class IgnoredParametersTest {

    private static final GenerationOptions PENALISED = GenerationOptions.NONE.withFrequencyPenalty(0.5).withSeed(7L);

    private static ChatCompletionRequest ask(boolean stream, GenerationOptions options) {
        return new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "hi")), stream).withOptions(options);
    }

    @Test
    void aMockSupportsEveryParameterUnlessToldOtherwise() {
        AetherTestGateway gateway = AetherTestGateway.of(MockLlm.named("primary").alwaysReplies("ok"));

        assertThat(gateway.chat(ask(false, PENALISED)).ignoredParameters()).isEmpty();
        assertThat(StreamResult.of(gateway.stream(ask(true, PENALISED))).ignoredParameters()).isEmpty();
    }

    @Test
    void theParametersTheAnsweringProviderIgnoredAreInTheResult() {
        MockLlm primary = MockLlm.named("primary").ignores(RequestParameter.FREQUENCY_PENALTY, RequestParameter.TOP_K).alwaysReplies("ok");
        AetherTestGateway gateway = AetherTestGateway.of(primary);

        assertThat(gateway.chat(ask(false, PENALISED)).ignoredParameters()).containsExactly(RequestParameter.FREQUENCY_PENALTY);
        assertThat(StreamResult.of(gateway.stream(ask(true, PENALISED))).ignoredParameters()).containsExactly(RequestParameter.FREQUENCY_PENALTY);
    }

    @Test
    void aStrictRequestGoesToTheProviderThatSupportsItAll() {
        MockLlm primary = MockLlm.named("primary").ignores(RequestParameter.SEED).alwaysReplies("from primary");
        MockLlm fallback = MockLlm.named("fallback").alwaysReplies("from fallback");
        AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);

        assertThat(gateway.chat(ask(false, PENALISED.withStrict(true))).text()).isEqualTo("from fallback");
        assertThat(primary.callCount()).isZero();
    }

    @Test
    void aStrictRequestNoProviderSupportsIsRefusedWithoutACall() {
        MockLlm primary = MockLlm.named("primary").ignores(RequestParameter.SEED).alwaysReplies("ok");

        ChatResult result = AetherTestGateway.of(primary).chat(ask(false, PENALISED.withStrict(true)));

        assertThat(result.error()).hasValueSatisfying(error -> {
            assertThat(error.errorCode()).isEqualTo("unsupported_parameter");
            assertThat(error.httpStatus()).isEqualTo(400);
        });
        assertThat(result.ignoredParameters()).isEmpty();
        assertThat(primary.callCount()).isZero();
    }

    @Test
    void resettingAMockAlsoForgetsWhatItIgnores() {
        MockLlm primary = MockLlm.named("primary").ignores(RequestParameter.SEED);
        primary.reset();

        assertThat(primary.ignoredParameters(ask(false, PENALISED))).isEmpty();
    }
}
