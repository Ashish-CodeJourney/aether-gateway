package com.aether.gateway.providers;

import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.AwsCredentialsProvider;
import com.aether.gateway.providers.anthropic.AnthropicAdapter;
import com.aether.gateway.providers.azure.AzureCredential;
import com.aether.gateway.providers.azure.AzureOpenAiAdapter;
import com.aether.gateway.providers.azure.AzureOpenAiSettings;
import com.aether.gateway.providers.bedrock.BedrockAdapter;
import com.aether.gateway.providers.bedrock.BedrockConverseAdapter;
import com.aether.gateway.providers.bedrock.BedrockSettings;
import com.aether.gateway.providers.bedrock.EventStreamFrames;
import com.aether.gateway.providers.gemini.GeminiAdapter;
import com.aether.gateway.providers.mock.MockProviderAdapter;
import com.aether.gateway.providers.ollama.OllamaAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatiblePreset;
import com.aether.gateway.providers.vertex.VertexAdapter;
import com.aether.gateway.providers.vertex.VertexPublisher;
import com.aether.gateway.providers.vertex.VertexSettings;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Map;

/**
 * One fixture per routing.yaml provider {@code type}: how to build that
 * type's adapter against a stub server, and what one streamed chunk
 * looks like in its wire format. Used by {@link UpstreamFailureContractTest}
 * to run the same failure table against every provider type.
 */
final class UpstreamFailureFixtures {

    static final String MODEL = "test-model";

    private UpstreamFailureFixtures() {
    }

    interface AdapterFactory {
        ProviderAdapter create(String baseUrl, RestClient.Builder rest, WebClient.Builder web);
    }

    /** The streaming wire formats behind the built-in adapters. */
    enum Wire {
        OPENAI_SSE("text/event-stream",
                """
                data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{"content":"Hello"},"finish_reason":null}]}

                """,
                """
                data: {"id": this is not json

                """),
        OLLAMA_NDJSON("application/x-ndjson",
                """
                {"model":"m","created_at":"2024-01-01T00:00:00Z","message":{"role":"assistant","content":"Hello"},"done":false}
                """,
                """
                {"model": this is not json}
                """),
        GEMINI_SSE("text/event-stream",
                """
                data: {"candidates":[{"content":{"parts":[{"text":"Hello"}],"role":"model"},"index":0}]}

                """,
                """
                data: {"candidates": this is not json

                """),
        ANTHROPIC_SSE("text/event-stream",
                """
                event: content_block_delta
                data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello"}}

                """,
                """
                event: content_block_delta
                data: {"type": this is not json

                """),
        BEDROCK_EVENT_STREAM("application/vnd.amazon.eventstream",
                EventStreamFrames.chunk("""
                        {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello"}}"""),
                EventStreamFrames.frame(
                        Map.of(":message-type", "event", ":event-type", "chunk", ":content-type", "application/json"),
                        "{\"bytes\": this is not json".getBytes(StandardCharsets.UTF_8))),
        CONVERSE_EVENT_STREAM("application/vnd.amazon.eventstream",
                EventStreamFrames.event("contentBlockDelta", """
                        {"contentBlockIndex":0,"delta":{"text":"Hello"}}"""),
                EventStreamFrames.event("contentBlockDelta", "{\"contentBlockIndex\": this is not json"));

        private final String contentType;
        private final byte[] chunk;
        private final byte[] malformedChunk;

        Wire(String contentType, String chunk, String malformedChunk) {
            this(contentType, chunk.getBytes(StandardCharsets.UTF_8), malformedChunk.getBytes(StandardCharsets.UTF_8));
        }

        Wire(String contentType, byte[] chunk, byte[] malformedChunk) {
            this.contentType = contentType;
            this.chunk = chunk;
            this.malformedChunk = malformedChunk;
        }

        String contentType() {
            return contentType;
        }

        /** One well-formed chunk that carries content, so the adapter emits a chunk for it. */
        byte[] chunk() {
            return chunk.clone();
        }

        /** A chunk framed correctly for this wire format whose payload is not JSON. */
        byte[] malformedChunk() {
            return malformedChunk.clone();
        }
    }

    record Fixture(String type, Wire wire, boolean embeddings, Class<? extends ProviderAdapter> adapterClass, AdapterFactory factory) {

        ProviderAdapter adapter(String baseUrl, RestClient.Builder rest, WebClient.Builder web) {
            return factory.create(baseUrl, rest, web);
        }

        @Override
        public String toString() {
            return type;
        }
    }

    /**
     * Provider types that cannot be put behind a stub server, with the
     * reason. Anything else in {@code BuiltInProviderTypes} needs a fixture.
     */
    static final Map<String, String> NOT_BEHIND_A_STUB = Map.of(
            "echo", "answers in-process and makes no upstream call, so it has no upstream failure to classify");

    /**
     * A second fixture for a type whose adapter speaks more than one wire
     * format; keyed by the label the table uses for it.
     */
    static final String VERTEX_GOOGLE = "vertex (publisher: google)";

    private static final AwsCredentials AWS = new AwsCredentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", null);

    static List<Fixture> all() {
        return List.of(
                new Fixture("mock", Wire.OPENAI_SSE, true, MockProviderAdapter.class,
                        (url, rest, web) -> new MockProviderAdapter("p", url, rest, web)),
                openAi("openai", OpenAiCompatiblePreset.OPENAI),
                openAi("openai-compatible", OpenAiCompatiblePreset.GENERIC),
                preset("openrouter"),
                preset("mistral"),
                preset("deepseek"),
                preset("xai"),
                preset("together"),
                preset("groq"),
                preset("cohere"),
                new Fixture("azure-openai", Wire.OPENAI_SSE, true, AzureOpenAiAdapter.class,
                        (url, rest, web) -> new AzureOpenAiAdapter(
                                new AzureOpenAiSettings("p", url, "2024-10-21", Map.of()), AzureCredential.apiKey("azure-key"), rest, web)),
                new Fixture("ollama", Wire.OLLAMA_NDJSON, true, OllamaAdapter.class,
                        (url, rest, web) -> new OllamaAdapter("p", url, null, rest, web)),
                new Fixture("gemini", Wire.GEMINI_SSE, true, GeminiAdapter.class,
                        (url, rest, web) -> new GeminiAdapter("p", url, "test-api-key", rest, web)),
                new Fixture("anthropic", Wire.ANTHROPIC_SSE, false, AnthropicAdapter.class,
                        (url, rest, web) -> new AnthropicAdapter("p", url, "test-api-key", 4096, rest, web)),
                new Fixture("bedrock", Wire.BEDROCK_EVENT_STREAM, false, BedrockAdapter.class,
                        (url, rest, web) -> new BedrockAdapter(bedrock(url), Clock.systemUTC(), rest, web)),
                new Fixture("bedrock-converse", Wire.CONVERSE_EVENT_STREAM, false, BedrockConverseAdapter.class,
                        (url, rest, web) -> new BedrockConverseAdapter(bedrock(url), Clock.systemUTC(), rest, web)),
                // Built with a fixed token instead of through the factory:
                // the factory insists on an https token endpoint, which a
                // plain-HTTP stub server cannot be.
                new Fixture("vertex", Wire.ANTHROPIC_SSE, false, VertexAdapter.class,
                        (url, rest, web) -> new VertexAdapter(
                                new VertexSettings("p", url, "acme-prod", "us-east5", 4096), () -> "ya29.token", rest, web)),
                new Fixture(VERTEX_GOOGLE, Wire.GEMINI_SSE, false, VertexAdapter.class,
                        (url, rest, web) -> new VertexAdapter(
                                new VertexSettings("p", url, "acme-prod", "us-central1", 4096, VertexPublisher.GOOGLE),
                                () -> "ya29.token", rest, web)));
    }

    private static Fixture openAi(String type, OpenAiCompatiblePreset preset) {
        return new Fixture(type, Wire.OPENAI_SSE, true, OpenAiCompatibleAdapter.class,
                (url, rest, web) -> new OpenAiCompatibleAdapter("p", url, "test-api-key", preset, rest, web));
    }

    private static Fixture preset(String type) {
        OpenAiCompatiblePreset preset = OpenAiCompatiblePreset.forType(type);
        return new Fixture(type, Wire.OPENAI_SSE, preset.embeddings(), OpenAiCompatibleAdapter.class,
                (url, rest, web) -> new OpenAiCompatibleAdapter("p", url, "test-api-key", preset, rest, web));
    }

    private static BedrockSettings bedrock(String baseUrl) {
        return new BedrockSettings("p", baseUrl, "us-east-1", AwsCredentialsProvider.fixed(AWS), 4096);
    }
}
