package com.aether.gateway.providers.openai;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.port.ProviderAdapter;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenAiCompatiblePresetTest {

    private static final String REPLY = """
            {"id":"c1","object":"chat.completion","created":1,"model":"m",
             "choices":[{"index":0,"message":{"role":"assistant","content":"Hi"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}
            """;

    @ParameterizedTest
    @ValueSource(strings = {"openrouter", "mistral", "deepseek", "xai", "together", "groq", "cohere"})
    void everyPresetSendsAPlainChatWithItsBearerKey(String type) throws IOException, InterruptedException {
        try (var server = new MockWebServer()) {
            server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(REPLY));

            ProviderResponse response = adapter(type, server).invoke(chat(GenerationOptions.NONE, null, null));

            assertThat(response).isInstanceOf(ProviderResponse.Completion.class);
            RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(request.getPath()).isEqualTo("/chat/completions");
            assertThat(request.getHeader("Authorization")).isEqualTo("Bearer k");
        }
    }

    @Test
    void deepSeekRefusesJsonSchemaStructuredOutputWith400() throws IOException {
        assertRefused("deepseek", chat(GenerationOptions.NONE, null,
                new ResponseFormat.JsonSchema("answer", "{\"type\":\"object\"}", true)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"openrouter", "mistral", "xai", "together", "groq", "cohere"})
    void presetsWhoseDocsDoNotRuleOutJsonSchemaPassItThrough(String type) throws IOException {
        assertSent(type, chat(GenerationOptions.NONE, null, new ResponseFormat.JsonSchema("answer", "{\"type\":\"object\"}", true)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"openrouter", "mistral", "deepseek", "xai", "together", "groq", "cohere"})
    void seedIsPassedThroughForTheProviderToDecide(String type) throws IOException {
        assertSent(type, chat(new GenerationOptions(null, List.of(), null, null, 42L), null, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"openrouter", "mistral", "deepseek", "xai", "together", "groq", "cohere"})
    void inlineDocumentsAndImageUrlsArePassedThroughForTheProviderToDecide(String type) throws IOException {
        assertSent(type, attached(Attachment.inline(Attachment.Kind.DOCUMENT, "application/pdf", "JVBERi0xLjQK")));
        assertSent(type, attached(Attachment.fromUrl(Attachment.Kind.IMAGE, "https://example.com/cat.png")));
    }

    @Test
    void cohereRefusesAReasoningEffortOtherThanHighWith400() throws IOException {
        assertRefused("cohere", chat(GenerationOptions.NONE, ThinkingConfig.fromReasoningEffort("low").orElseThrow(), null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"deepseek", "xai", "groq"})
    void presetsWithoutAnEmbeddingsApiDoNotCallUpstream(String type) throws IOException {
        try (var server = new MockWebServer()) {
            EmbeddingOutcome outcome = adapter(type, server).embed(new EmbeddingRequest("e", List.of("hi"), null));

            assertThat(outcome).isInstanceOf(EmbeddingOutcome.Failure.class);
            assertThat(server.getRequestCount()).isZero();
        }
    }

    @Test
    void onlyGroqAmongThePresetsKeepsTheOpenAiBatchApi() throws IOException {
        try (var server = new MockWebServer()) {
            assertThat(adapter("groq", server).batches()).isPresent();
            assertThat(adapter("openrouter", server).batches()).isEmpty();
            assertThat(adapter("xai", server).batches()).isEmpty();
        }
    }

    @Test
    void anUnknownPresetNameIsRejected() {
        assertThatThrownBy(() -> OpenAiCompatiblePreset.forType("nope")).isInstanceOf(IllegalArgumentException.class);
    }

    private static void assertSent(String type, ChatCompletionRequest request) throws IOException {
        try (var server = new MockWebServer()) {
            server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(REPLY));

            adapter(type, server).invoke(request);

            assertThat(server.getRequestCount()).isEqualTo(1);
        }
    }

    private static void assertRefused(String type, ChatCompletionRequest request) throws IOException {
        try (var server = new MockWebServer()) {
            ProviderResponse response = adapter(type, server).invoke(request);

            assertThat(response).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                    error -> assertThat(error.httpStatus()).isEqualTo(400));
            assertThat(server.getRequestCount()).isZero();
        }
    }

    private static ProviderAdapter adapter(String type, MockWebServer server) {
        return new OpenAiCompatibleAdapter(type, server.url("/").toString().replaceAll("/$", ""), "k",
                OpenAiCompatiblePreset.forType(type), RestClient.builder(), WebClient.builder());
    }

    private static ChatCompletionRequest attached(Attachment attachment) {
        return new ChatCompletionRequest("m", List.of(new ChatMessage("user", "describe", List.of(), null, null, List.of(), List.of(attachment))),
                false, null, List.of(), null, null, GenerationOptions.NONE, null);
    }

    private static ChatCompletionRequest chat(GenerationOptions options, ThinkingConfig thinking, ResponseFormat format) {
        return new ChatCompletionRequest("m", List.of(new ChatMessage("user", "hi")), false, null, List.of(), null, thinking, options, format);
    }
}
