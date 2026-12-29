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
import java.util.Optional;

/**
 * One fixture per routing.yaml provider {@code type}: how to build that
 * type's adapter against a stub server, and what one streamed chunk
 * looks like in its wire format. Used by {@link UpstreamFailureContractTest}
 * to run the same failure table against every provider type.
 */
final class UpstreamFailureFixtures {

    static final String MODEL = "test-model";

    private static final String NO_CONTENT_FILTER = "";

    private static final String ANTHROPIC_REFUSAL = """
            {"id":"m1","type":"message","role":"assistant","model":"m","content":[],"stop_reason":"refusal","usage":{"input_tokens":1,"output_tokens":1}}
            """;

    /** Provider types whose API has no way to say that a content filter blocked an answer, with what that rests on. */
    static final Map<String, String> WITHOUT_A_CONTENT_FILTER = Map.of(
            "ollama", "runs a local model with no filter of its own; its API reference lists done_reason values and errors, none for blocked content");

    /** A part of the key, which some providers quote when they refuse it. */
    static final String QUOTED_KEY = "sk-quot***key";

    /**
     * How a provider type answers a key it does not accept, as its public
     * documentation has it. {@code reportedAs} is the status the gateway
     * gives the failure, {@code code} the machine-readable name the
     * provider gives it, if any.
     */
    record RefusedKey(int status, Map<String, String> headers, String body, int reportedAs, Optional<String> code) {

        static RefusedKey of(int status, String body) {
            return new RefusedKey(status, Map.of(), body, status, Optional.empty());
        }

        RefusedKey named(String name) {
            return new RefusedKey(status, headers, body, reportedAs, Optional.of(name));
        }

        RefusedKey reportedAs(int other) {
            return new RefusedKey(status, headers, body, other, code);
        }

        RefusedKey withHeader(String name, String value) {
            return new RefusedKey(status, Map.of(name, value), body, reportedAs, code);
        }
    }

    private static final RefusedKey OPENAI_STYLE = RefusedKey.of(401, """
            {"error":{"message":"Incorrect API key provided: %s.","type":"invalid_request_error","param":null,"code":"invalid_api_key"}}"""
            .formatted(QUOTED_KEY)).named("invalid_api_key");
    private static final RefusedKey GOOGLE_CLOUD = RefusedKey.of(401, """
            {"error":{"code":401,"message":"Request had invalid authentication credentials.","status":"UNAUTHENTICATED"}}""").named("UNAUTHENTICATED");
    private static final RefusedKey AWS_REFUSAL = RefusedKey.of(403, """
            {"message":"The security token included in the request is invalid."}""")
            .withHeader("x-amzn-ErrorType", "UnrecognizedClientException:http://internal.amazon.com/coral/com.amazon.coral.service/")
            .named("UnrecognizedClientException");

    private static final Map<String, RefusedKey> REFUSED_KEYS = Map.ofEntries(
            Map.entry("mock", OPENAI_STYLE),
            Map.entry("openai", OPENAI_STYLE),
            Map.entry("openai-compatible", OPENAI_STYLE),
            Map.entry("together", OPENAI_STYLE),
            Map.entry("groq", OPENAI_STYLE),
            Map.entry("openrouter", RefusedKey.of(401, """
                    {"error":{"code":401,"message":"Invalid credentials"}}""")),
            Map.entry("mistral", RefusedKey.of(401, """
                    {"detail":"Invalid API Key"}""")),
            Map.entry("deepseek", RefusedKey.of(401, """
                    {"error":{"message":"Authentication Fails, Your api key: %s is invalid","type":"authentication_error","param":null,"code":"invalid_request_error"}}"""
                    .formatted(QUOTED_KEY)).named("authentication_error")),
            Map.entry("xai", RefusedKey.of(400, """
                    {"code":"Client specified an invalid argument","error":"Incorrect API key provided: %s. You can obtain an API key from https://console.x.ai."}"""
                    .formatted(QUOTED_KEY)).reportedAs(401)),
            Map.entry("cohere", RefusedKey.of(401, """
                    {"message":"invalid api token"}""")),
            Map.entry("azure-openai", RefusedKey.of(401, """
                    {"error":{"code":"401","message":"Access denied due to invalid subscription key or wrong API endpoint."}}""")),
            Map.entry("ollama", RefusedKey.of(401, """
                    {"error":"unauthorized"}""")),
            Map.entry("gemini", RefusedKey.of(400, """
                    {"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT","details":[
                      {"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"API_KEY_INVALID","domain":"googleapis.com","metadata":{"service":"generativelanguage.googleapis.com"}}]}}""")
                    .reportedAs(401).named("API_KEY_INVALID")),
            Map.entry("anthropic", RefusedKey.of(401, """
                    {"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""").named("authentication_error")),
            Map.entry("bedrock", AWS_REFUSAL),
            Map.entry("bedrock-converse", AWS_REFUSAL),
            Map.entry("vertex", GOOGLE_CLOUD),
            Map.entry(UpstreamFailureFixtures.VERTEX_GOOGLE, GOOGLE_CLOUD));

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

                """,
                """
                data: {"id":"c1","error":{"code":500,"type":"server_error","message":"boom"},"choices":[{"index":0,"delta":{"content":""},"finish_reason":"error"}]}

                """,
                """
                data: {"id":"c1","choices":[{"index":0,"delta":{},"finish_reason":"content_filter"}]}

                data: [DONE]

                """,
                """
                {"id":"c1","object":"chat.completion","created":1,"model":"m","choices":[{"index":0,"message":{"role":"assistant","content":""},"finish_reason":"content_filter"}],"usage":{"prompt_tokens":1,"completion_tokens":0,"total_tokens":1}}
                """),
        OLLAMA_NDJSON("application/x-ndjson",
                """
                {"model":"m","created_at":"2024-01-01T00:00:00Z","message":{"role":"assistant","content":"Hello"},"done":false}
                """,
                """
                {"model": this is not json}
                """,
                """
                {"error":"an error was encountered while running the model"}
                """,
                NO_CONTENT_FILTER,
                NO_CONTENT_FILTER),
        GEMINI_SSE("text/event-stream",
                """
                data: {"candidates":[{"content":{"parts":[{"text":"Hello"}],"role":"model"},"index":0}]}

                """,
                """
                data: {"candidates": this is not json

                """,
                """
                data: {"error":{"code":500,"message":"An internal error has occurred","status":"INTERNAL"}}

                """,
                """
                data: {"candidates":[{"finishReason":"SAFETY","index":0}]}

                """,
                """
                {"candidates":[{"finishReason":"SAFETY","index":0}],"usageMetadata":{"promptTokenCount":1}}
                """),
        ANTHROPIC_SSE("text/event-stream",
                """
                event: content_block_delta
                data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello"}}

                """,
                """
                event: content_block_delta
                data: {"type": this is not json

                """,
                """
                event: error
                data: {"type":"error","error":{"type":"api_error","message":"Internal server error"}}

                """,
                """
                event: message_delta
                data: {"type":"message_delta","delta":{"stop_reason":"refusal"},"usage":{"output_tokens":1}}

                event: message_stop
                data: {"type":"message_stop"}

                """,
                ANTHROPIC_REFUSAL),
        BEDROCK_EVENT_STREAM("application/vnd.amazon.eventstream",
                EventStreamFrames.chunk("""
                        {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello"}}"""),
                EventStreamFrames.frame(
                        Map.of(":message-type", "event", ":event-type", "chunk", ":content-type", "application/json"),
                        "{\"bytes\": this is not json".getBytes(StandardCharsets.UTF_8)),
                EventStreamFrames.exception("internalServerException", "boom"),
                EventStreamFrames.chunk("""
                        {"type":"message_delta","delta":{"stop_reason":"refusal"},"usage":{"output_tokens":1}}"""),
                ANTHROPIC_REFUSAL.getBytes(StandardCharsets.UTF_8)),
        CONVERSE_EVENT_STREAM("application/vnd.amazon.eventstream",
                EventStreamFrames.event("contentBlockDelta", """
                        {"contentBlockIndex":0,"delta":{"text":"Hello"}}"""),
                EventStreamFrames.event("contentBlockDelta", "{\"contentBlockIndex\": this is not json"),
                EventStreamFrames.exception("internalServerException", "boom"),
                EventStreamFrames.event("messageStop", "{\"stopReason\":\"content_filtered\"}"),
                """
                {"output":{"message":{"role":"assistant","content":[{"text":"blocked"}]}},"stopReason":"content_filtered","usage":{"inputTokens":1,"outputTokens":1}}
                """.getBytes(StandardCharsets.UTF_8));

        private final String contentType;
        private final byte[] chunk;
        private final byte[] malformedChunk;
        private final byte[] errorChunk;
        private final byte[] filteredEnding;
        private final byte[] filteredAnswer;

        Wire(String contentType, String chunk, String malformedChunk, String errorChunk, String filteredEnding, String filteredAnswer) {
            this(contentType, bytes(chunk), bytes(malformedChunk), bytes(errorChunk), bytes(filteredEnding), bytes(filteredAnswer));
        }

        Wire(String contentType, byte[] chunk, byte[] malformedChunk, byte[] errorChunk, byte[] filteredEnding, byte[] filteredAnswer) {
            this.contentType = contentType;
            this.chunk = chunk;
            this.malformedChunk = malformedChunk;
            this.errorChunk = errorChunk;
            this.filteredEnding = filteredEnding;
            this.filteredAnswer = filteredAnswer;
        }

        private static byte[] bytes(String text) {
            return text.getBytes(StandardCharsets.UTF_8);
        }

        /** The provider's own way to say, inside a stream it answered 200, that it failed on its side. */
        byte[] errorChunk() {
            return errorChunk.clone();
        }

        /** How this wire format ends a stream whose answer the provider's content filter blocked. */
        byte[] filteredEnding() {
            return filteredEnding.clone();
        }

        /** The non-streamed answer of a provider whose content filter blocked it. */
        byte[] filteredAnswer() {
            return filteredAnswer.clone();
        }

        /** The provider's own error object, saying that it failed, as the whole body of a 200. */
        byte[] errorAnswer() {
            return bytes(switch (this) {
                case OPENAI_SSE -> "{\"error\":{\"code\":\"server_error\",\"type\":\"server_error\",\"message\":\"boom\"}}";
                case OLLAMA_NDJSON -> "{\"error\":\"an error was encountered while running the model\"}";
                case GEMINI_SSE -> "{\"error\":{\"code\":500,\"message\":\"An internal error has occurred\",\"status\":\"INTERNAL\"}}";
                case ANTHROPIC_SSE, BEDROCK_EVENT_STREAM ->
                        "{\"type\":\"error\",\"error\":{\"type\":\"api_error\",\"message\":\"Internal server error\"}}";
                case CONVERSE_EVENT_STREAM -> "{\"__type\":\"InternalServerException\",\"message\":\"boom\"}";
            });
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

        RefusedKey refusedKey() {
            return Optional.ofNullable(REFUSED_KEYS.get(type))
                    .orElseThrow(() -> new AssertionError("How does provider type '" + type + "' answer a key it does not accept?"));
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
