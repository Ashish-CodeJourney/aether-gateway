package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class RequestParameterTest {

    private static final String TOOL = "{\"type\":\"function\",\"function\":{\"name\":\"lookup\"}}";

    private static ChatCompletionRequest request(Double temperature, List<String> tools, GenerationOptions options) {
        return new ChatCompletionRequest("m", List.of(new ChatMessage("user", "hi")), false, temperature, tools, null, null, options);
    }

    private static ChatCompletionRequest withEverything() {
        return request(0.5, List.of(TOOL), new GenerationOptions(10, List.of("END"), 0.9, 40, 7L)
                .withFrequencyPenalty(0.5).withPresencePenalty(-0.5).withLogitBias(Map.of("50256", -100)).withParallelToolCalls(false))
                .withThinking(new ThinkingConfig(2048));
    }

    @ParameterizedTest
    @EnumSource(RequestParameter.class)
    void isAskedForByARequestThatSetsItAndNotByOneThatDoesNot(RequestParameter parameter) {
        assertThat(parameter.isAskedForBy(withEverything())).isTrue();
        assertThat(parameter.isAskedForBy(request(null, null, GenerationOptions.NONE))).isFalse();
    }

    @ParameterizedTest
    @EnumSource(RequestParameter.class)
    void isRemovedAloneLeavingEveryOtherParameterInPlace(RequestParameter parameter) {
        ChatCompletionRequest without = parameter.removeFrom(withEverything());

        assertThat(Stream.of(RequestParameter.values()).filter(p -> !p.isAskedForBy(without))).containsExactly(parameter);
        assertThat(without.tools()).containsExactly(TOOL);
        assertThat(without.messages()).isEqualTo(withEverything().messages());
    }

    @Test
    void aValueThatAsksForNothingIsNotCounted() {
        ChatCompletionRequest neutral = request(null, List.of(TOOL), GenerationOptions.NONE
                .withFrequencyPenalty(0.0).withPresencePenalty(-0.0).withLogitBias(Map.of()).withParallelToolCalls(true));

        assertThat(RequestParameter.askedForBy(neutral)).isEmpty();
    }

    @Test
    void parallelToolCallsAsksForNothingWithoutTools() {
        ChatCompletionRequest noTools = request(null, null, GenerationOptions.NONE.withParallelToolCalls(false));

        assertThat(RequestParameter.askedForBy(noTools)).isEmpty();
    }

    @Test
    void namesAreTheOnesTheChatCompletionsApiUses() {
        assertThat(Stream.of(RequestParameter.values()).map(RequestParameter::wireName)).containsExactly(
                "temperature", "top_p", "top_k", "max_tokens", "stop", "seed",
                "frequency_penalty", "presence_penalty", "logit_bias", "parallel_tool_calls", "reasoning_effort");
    }
}
