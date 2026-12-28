package com.aether.gateway.providers.openai;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.gemini.wire.WireGeminiGenerationConfig;
import com.aether.gateway.providers.ollama.wire.WireOllamaOptions;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;

/** What an adapter outside this module, compiled against an earlier release, still gets. */
class OpenAiWireMappingTest {

    private static final JsonMapper JSON = JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

    private static final class OlderAdapter implements ProviderAdapter {
        @Override
        public String providerName() {
            return "older";
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void theSharedMappingSendsNoParameterThatAnAdapterWhichDeclaresNothingReportsAsIgnored() {
        ChatCompletionRequest request = new ChatCompletionRequest("m", List.of(new ChatMessage("user", "hi")), false, 0.4,
                List.of("{\"type\":\"function\",\"function\":{\"name\":\"f\"}}"))
                .withOptions(GenerationOptions.NONE.withSeed(7L).withTopP(0.8).withTopK(40).withFrequencyPenalty(0.5)
                        .withPresencePenalty(0.5).withLogitBias(Map.of("1", 1)).withParallelToolCalls(false));

        JsonNode wire = JSON.valueToTree(OpenAiWireMapping.toWireRequest(request, false));

        assertThat(wire.propertyNames()).contains("temperature", "seed", "top_p")
                .doesNotContain("top_k", "frequency_penalty", "presence_penalty", "logit_bias", "parallel_tool_calls");
        assertThat(new OlderAdapter().ignoredParameters(request)).containsExactlyInAnyOrder(RequestParameter.FREQUENCY_PENALTY,
                RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS, RequestParameter.PARALLEL_TOOL_CALLS);
    }

    @Test
    void theWireRecordsKeepTheConstructorsTheyHad() {
        assertThat(new WireGeminiGenerationConfig(0.4, 5, List.of(), 0.8, 40, 7L, null, null, null).topK()).isEqualTo(40);
        assertThat(new WireOllamaOptions(0.4, 5, List.of(), 0.8, 40, 7L).seed()).isEqualTo(7L);
    }
}
