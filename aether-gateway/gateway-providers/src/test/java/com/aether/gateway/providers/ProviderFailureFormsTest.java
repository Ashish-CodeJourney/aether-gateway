package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.FailureClassifier;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.providers.bedrock.EventStreamFrames;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The forms each provider has of its own for a failure that arrives
 * under a 200, a blocked answer and a finished stream. What the gateway
 * makes of a failure is the one table in {@link UpstreamFailureContractTest};
 * this is about recognising it.
 */
class ProviderFailureFormsTest {

    private record Streamed(List<StreamChunk> chunks, UpstreamFailure failure) {
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"code\":429,\"message\":\"m\"}                                       | 429 | provider_error       | true",
            "{\"code\":\"502\",\"message\":\"m\"}                                   | 502 | provider_error       | true",
            "{\"code\":\"rate_limit_exceeded\",\"message\":\"m\"}                   | 429 | provider_error       | true",
            "{\"type\":\"server_error\",\"code\":null,\"message\":\"m\"}            | 500 | provider_error       | true",
            "{\"type\":\"overloaded_error\",\"message\":\"m\"}                      | 529 | provider_error       | true",
            "{\"type\":\"invalid_request_error\",\"code\":null,\"message\":\"m\"}   | 400 | provider_error       | false",
            "{\"type\":\"invalid_request_error\",\"code\":\"invalid_api_key\"}      | 401 | provider_auth_failed | true",
            "{\"code\":200,\"message\":\"m\"}                                       | 500 | provider_error       | true",
            "{\"message\":\"no code at all\"}                                       | 500 | provider_error       | true",
            "\"just a string\"                                                      | 500 | provider_error       | true",
            "{\"code\":403,\"message\":\"m\",\"metadata\":{\"error_type\":\"content_policy_violation\"}} | 400 | content_filtered | false",
            "{\"code\":403,\"message\":\"m\",\"metadata\":{\"reasons\":[\"violence\"]}}                  | 400 | content_filtered | false"})
    void anErrorObjectFromAnOpenAiCompatibleProviderIsReadTheSameInAStreamAndInABody(String error, int status, String code, boolean retryable)
            throws IOException {
        UpstreamFailure streamed = stream("openrouter", sse("{\"id\":\"c1\",\"error\":" + error + "}")).failure();
        UpstreamFailure answered = chat("openrouter", 200, "{\"id\":\"c1\",\"error\":" + error + "}");

        assertThat(streamed).isEqualTo(answered);
        assertThat(streamed.httpStatus()).isEqualTo(status);
        assertThat(streamed.errorCode()).isEqualTo(code);
        assertThat(FailureClassifier.failsOver(streamed.asProviderError())).isEqualTo(retryable);
    }

    @Test
    void aStreamThatFinishesWithAnErrorButNoErrorObjectIsAFailure() throws IOException {
        assertThat(stream("openrouter", sse("{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"error\"}]}")).failure())
                .extracting(UpstreamFailure::httpStatus, UpstreamFailure::retryable).containsExactly(500, true);
    }

    @Test
    void anErrorOllamaReportsUnderA200IsAFailureOfTheProvider() throws IOException {
        assertThat(chat("ollama", 200, "{\"error\":\"model runner has unexpectedly stopped\"}"))
                .isEqualTo(new UpstreamFailure(500, "provider_error", "model runner has unexpectedly stopped", true));
    }

    @Test
    void aGoogleErrorInsideAStreamKeepsTheWaitItAsksFor() throws IOException {
        UpstreamFailure failure = stream("gemini", sse("""
                {"error":{"code":429,"message":"Resource exhausted","status":"RESOURCE_EXHAUSTED","details":[{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"20s"}]}}""")).failure();

        assertThat(failure.httpStatus()).isEqualTo(429);
        assertThat(failure.retryAfter()).contains(Duration.ofSeconds(20));
    }

    @ParameterizedTest
    @ValueSource(strings = {"openai", "azure-openai"})
    void aPromptTheFilterRefusesUpFrontIsFilteredContentAndNamesWhatWasFound(String type) throws IOException {
        String body = """
                {"error":{"message":"The response was filtered","type":null,"param":"prompt","code":"content_filter","status":400,
                 "innererror":{"code":"ResponsibleAIPolicyViolation","content_filter_result":{
                   "hate":{"filtered":false,"severity":"safe"},"violence":{"filtered":true,"severity":"high"},"jailbreak":{"filtered":true,"detected":true}}}}}""";

        assertFiltered(chat(type, 400, body), "violence, jailbreak");
        assertFiltered(stream(type, new MockResponse().setResponseCode(400).setHeader("Content-Type", "application/json").setBody(body)).failure(),
                "violence, jailbreak");
    }

    @Test
    void inputOpenRouterFlagsUnderA403IsFilteredContentAndNotARefusedKey() throws IOException {
        assertFiltered(chat("openrouter", 403, """
                {"error":{"code":403,"message":"flagged","metadata":{"reasons":["harassment"],"flagged_input":"x","provider_name":"p","model_slug":"m"}}}"""),
                "harassment");
    }

    @Test
    void anAnswerAzureFiltersPartWayNamesTheCategory() throws IOException {
        Streamed streamed = stream("azure-openai", sse(
                "{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hello\"},\"finish_reason\":null}]}",
                "{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"content_filter\",\"content_filter_results\":{\"self_harm\":{\"filtered\":true,\"severity\":\"medium\"}}}]}",
                "[DONE]"));

        assertThat(streamed.chunks()).hasSize(1);
        assertFiltered(streamed.failure(), "self_harm");
    }

    @ParameterizedTest
    @ValueSource(strings = {"gemini", UpstreamFailureFixtures.VERTEX_GOOGLE})
    void aPromptGeminiBlocksHasNoCandidatesAndNamesTheReason(String type) throws IOException {
        String blocked = "{\"promptFeedback\":{\"blockReason\":\"PROHIBITED_CONTENT\"},\"usageMetadata\":{\"promptTokenCount\":4}}";

        assertFiltered(chat(type, 200, blocked), "PROHIBITED_CONTENT");
        assertFiltered(stream(type, sse(blocked)).failure(), "PROHIBITED_CONTENT");
    }

    @ParameterizedTest
    @ValueSource(strings = {"SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "IMAGE_SAFETY", "IMAGE_PROHIBITED_CONTENT", "MODEL_ARMOR"})
    void everyFinishReasonGeminiGivesForBlockedContentIsFilteredContent(String reason) throws IOException {
        assertFiltered(chat("gemini", 200, "{\"candidates\":[{\"finishReason\":\"" + reason + "\",\"index\":0}]}"), reason);
    }

    @Test
    void aGeminiStreamMayCarryAChunkWithoutCandidates() throws IOException {
        Streamed streamed = stream("gemini", sse(
                "{\"usageMetadata\":{\"promptTokenCount\":4}}",
                "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hi\"}],\"role\":\"model\"},\"finishReason\":\"STOP\",\"index\":0}]}"));

        assertThat(streamed.failure()).isNull();
        assertThat(streamed.chunks()).extracting(StreamChunk::deltaContent).containsExactly("Hi");
    }

    @ParameterizedTest
    @ValueSource(strings = {"anthropic", "vertex", "bedrock"})
    void aRefusalFromClaudeNamesThePolicyCategory(String type) throws IOException {
        String delta = "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"refusal\",\"stop_details\":{\"type\":\"refusal\",\"category\":\"cyber\"}}}";

        assertFiltered(chat(type, 200, "{\"id\":\"m\",\"content\":[],\"stop_reason\":\"refusal\",\"stop_details\":{\"type\":\"refusal\",\"category\":\"cyber\"}}"), "cyber");
        assertFiltered(stream(type, "bedrock".equals(type) ? frames(EventStreamFrames.chunk(delta)) : sse(delta)).failure(), "cyber");
    }

    @Test
    void anInterventionOfABedrockGuardrailIsFilteredContent() throws IOException {
        assertFiltered(chat("bedrock", 200,
                "{\"id\":\"m\",\"content\":[{\"type\":\"text\",\"text\":\"Sorry\"}],\"stop_reason\":\"end_turn\",\"amazon-bedrock-guardrailAction\":\"INTERVENED\"}"),
                "guardrail_intervened");
        assertFiltered(stream("bedrock", frames(EventStreamFrames.chunk(
                "{\"type\":\"message_stop\",\"amazon-bedrock-guardrailAction\":\"INTERVENED\"}"))).failure(), "guardrail_intervened");
        assertFiltered(chat("bedrock-converse", 200,
                "{\"output\":{\"message\":{\"role\":\"assistant\",\"content\":[{\"text\":\"Sorry\"}]}},\"stopReason\":\"guardrail_intervened\"}"), "guardrail_intervened");
        assertFiltered(stream("bedrock-converse", frames(EventStreamFrames.event("messageStop", "{\"stopReason\":\"guardrail_intervened\"}"))).failure(),
                "guardrail_intervened");
    }

    @Test
    void anAnswerThatWasNotBlockedByAGuardrailIsAnAnswer() throws IOException {
        assertThat(chat("bedrock", 200,
                "{\"id\":\"m\",\"content\":[{\"type\":\"text\",\"text\":\"Hi\"}],\"stop_reason\":\"end_turn\",\"amazon-bedrock-guardrailAction\":\"NONE\"}")).isNull();
    }

    @Test
    void aStreamIsCompleteOnceItGaveAFinishReasonEvenWithoutItsClosingEvent() throws IOException {
        assertComplete(stream("openai", sse("{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hi\"},\"finish_reason\":\"length\"}]}")), "length");
        assertComplete(stream("anthropic", sse("{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"max_tokens\"}}")), "length");
        assertComplete(stream("bedrock-converse", frames(EventStreamFrames.event("messageStop", "{\"stopReason\":\"max_tokens\"}"))), "length");
    }

    @Test
    void anOpenAiCompatibleStreamIsCompleteAtDoneEvenWithoutAFinishReason() throws IOException {
        Streamed streamed = stream("openai-compatible", sse(
                "{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hi\"},\"finish_reason\":null}]}", "[DONE]"));

        assertThat(streamed.failure()).isNull();
        assertThat(streamed.chunks()).extracting(StreamChunk::last).containsExactly(false, true);
    }

    @Test
    void aFinishedStreamHasExactlyOneLastChunk() throws IOException {
        Streamed anthropic = stream("anthropic", sse(
                "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}", "{\"type\":\"message_stop\"}"));
        Streamed converse = stream("bedrock-converse", frames(
                EventStreamFrames.event("messageStop", "{\"stopReason\":\"end_turn\"}"),
                EventStreamFrames.event("metadata", "{\"usage\":{\"inputTokens\":1,\"outputTokens\":2}}")));

        assertComplete(anthropic, "stop");
        assertComplete(converse, "stop");
        assertThat(converse.chunks().getFirst().usage()).isNotNull();
    }

    @Test
    void aKeepAliveCommentInAStreamIsNotAChunk() throws IOException {
        Streamed streamed = stream("openrouter", new MockResponse().setHeader("Content-Type", "text/event-stream").setBody("""
                : OPENROUTER PROCESSING

                data: {"id":"c1","choices":[{"index":0,"delta":{"content":"Hi"},"finish_reason":"stop"}]}

                data: [DONE]

                """));

        assertComplete(streamed, "stop");
    }

    private static void assertComplete(Streamed streamed, String finishReason) {
        assertThat(streamed.failure()).isNull();
        assertThat(streamed.chunks()).singleElement().satisfies(chunk -> {
            assertThat(chunk.last()).isTrue();
            assertThat(chunk.finishReason()).isEqualTo(finishReason);
        });
    }

    private static void assertFiltered(UpstreamFailure failure, String category) {
        assertThat(failure).isNotNull();
        assertThat(failure.errorCode()).isEqualTo("content_filtered");
        assertThat(failure.httpStatus()).isEqualTo(400);
        assertThat(failure.retryable()).isFalse();
        assertThat(failure.message()).endsWith(": " + category);
    }

    private static MockResponse sse(String... events) {
        StringBuilder body = new StringBuilder();
        List.of(events).forEach(event -> body.append("data: ").append(event.strip()).append("\n\n"));
        return new MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body.toString());
    }

    private static MockResponse frames(byte[]... frames) {
        return new MockResponse().setHeader("Content-Type", "application/vnd.amazon.eventstream")
                .setBody(new Buffer().write(EventStreamFrames.concat(frames)));
    }

    /** The failure, or null when the adapter answered. */
    private static UpstreamFailure chat(String type, int status, String body) throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json")
                    .setBody(new Buffer().write(body.getBytes(StandardCharsets.UTF_8))));
            return adapter(type, server).invoke(request(false)) instanceof ProviderResponse.ProviderError error
                    ? new UpstreamFailure(error.httpStatus(), error.errorCode(), error.message(), error.retryable(), error.retryAfter())
                    : null;
        }
    }

    private static Streamed stream(String type, MockResponse response) throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(response);
            List<StreamChunk> chunks = new ArrayList<>();
            try {
                JdkFlowAdapter.flowPublisherToFlux(adapter(type, server).invokeStreaming(request(true)))
                        .doOnNext(chunks::add)
                        .blockLast(Duration.ofSeconds(20));
                return new Streamed(List.copyOf(chunks), null);
            } catch (ProviderStreamException failure) {
                return new Streamed(List.copyOf(chunks), UpstreamFailure.from(failure));
            }
        }
    }

    private static com.aether.gateway.core.port.ProviderAdapter adapter(String type, MockWebServer server) {
        String url = server.url("/").toString();
        return UpstreamFailureFixtures.all().stream().filter(fixture -> fixture.type().equals(type)).findFirst().orElseThrow()
                .adapter(url.substring(0, url.length() - 1), RestClient.builder(), WebClient.builder());
    }

    private static ChatCompletionRequest request(boolean stream) {
        return new ChatCompletionRequest(UpstreamFailureFixtures.MODEL, List.of(new ChatMessage("user", "hello")), stream);
    }
}
