package com.aether.gateway.providers.bedrock;

import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.AwsCredentialsProvider;
import com.aether.gateway.core.sigv4.SigV4Request;
import com.aether.gateway.core.sigv4.SigV4Scope;
import com.aether.gateway.core.sigv4.SigV4Signer;
import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.ProviderAdapterContractTest;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class BedrockConverseAdapterContractTest extends ProviderAdapterContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-11-30T09:15:30Z");
    private static final AwsCredentials CREDENTIALS =
            new AwsCredentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", "session-token");
    private static final String MODEL_ID = "meta.llama3-3-70b-instruct-v1:0";
    private static final String TIME_TOOL = """
            {"type":"function","function":{"name":"get_time","description":"Current time","parameters":{"type":"object","properties":{"tz":{"type":"string"}}}}}""";

    @Override
    protected ProviderAdapter createAdapter(String baseUrl) {
        return adapter(baseUrl, CREDENTIALS);
    }

    private static BedrockConverseAdapter adapter(String baseUrl, AwsCredentials credentials) {
        return new BedrockConverseAdapter(
                new BedrockSettings("bedrock-converse-test", baseUrl, "us-east-1", AwsCredentialsProvider.fixed(credentials), 4096),
                Clock.fixed(NOW, ZoneOffset.UTC),
                RestClient.builder(),
                WebClient.builder());
    }

    @Override
    protected MockResponse successResponse() {
        return jsonResponse(200, """
                {
                  "output": {"message": {"role": "assistant", "content": [{"text": "Hello from "}, {"text": "Llama"}]}},
                  "stopReason": "end_turn",
                  "usage": {"inputTokens": 7, "outputTokens": 4, "totalTokens": 11},
                  "metrics": {"latencyMs": 321}
                }
                """);
    }

    @Override
    protected String expectedSuccessContent() {
        return "Hello from Llama";
    }

    @Override
    protected MockResponse rateLimitResponse() {
        return jsonResponse(429, """
                {"message": "Too many requests, please wait before trying again."}
                """).setHeader("x-amzn-ErrorType", "ThrottlingException");
    }

    @Override
    protected MockResponse serverErrorResponse() {
        return jsonResponse(500, """
                {"message": "Internal server error"}
                """).setHeader("x-amzn-ErrorType", "InternalServerException");
    }

    @Override
    protected MockResponse streamingResponse() {
        return eventStream(EventStreamFrames.concat(
                EventStreamFrames.event("messageStart", """
                        {"role":"assistant","p":"abcd"}"""),
                EventStreamFrames.event("contentBlockDelta", """
                        {"contentBlockIndex":0,"delta":{"text":"Hello "}}"""),
                EventStreamFrames.event("contentBlockDelta", """
                        {"contentBlockIndex":0,"delta":{"text":"from Llama"}}"""),
                EventStreamFrames.event("contentBlockStop", """
                        {"contentBlockIndex":0}"""),
                EventStreamFrames.event("messageStop", """
                        {"stopReason":"end_turn"}"""),
                EventStreamFrames.event("metadata", """
                        {"usage":{"inputTokens":7,"outputTokens":4,"totalTokens":11},"metrics":{"latencyMs":321}}""")));
    }

    @Override
    protected String expectedStreamedContent() {
        return "Hello from Llama";
    }

    @Override
    protected Usage expectedStreamedUsage() {
        return Usage.of(7, 4);
    }

    private static MockResponse eventStream(byte[] frames) {
        return new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/vnd.amazon.eventstream")
                .setBody(new Buffer().write(frames));
    }

    private static ChatCompletionRequest request(boolean stream) {
        return new ChatCompletionRequest(MODEL_ID, List.of(
                new ChatMessage("system", "Be brief."),
                new ChatMessage("user", "hi")), stream);
    }

    private static ChatCompletionRequest withOptions(GenerationOptions options) {
        return new ChatCompletionRequest(MODEL_ID, List.of(new ChatMessage("user", "hi")), false, null, List.of(), null, null, options);
    }

    private List<ProviderResponse.StreamChunk> streamed(ChatCompletionRequest request) {
        return JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(request))
                .collectList()
                .block(Duration.ofSeconds(10));
    }

    private Throwable streamFailure(ProviderAdapter target, ChatCompletionRequest request) {
        return JdkFlowAdapter.flowPublisherToFlux(target.invokeStreaming(request))
                .then()
                .map(ignored -> (Throwable) new AssertionError("stream completed without an error"))
                .onErrorResume(Mono::just)
                .block(Duration.ofSeconds(10));
    }

    private JsonNode sentBody() throws InterruptedException {
        return JSON.readTree(server.takeRequest(5, TimeUnit.SECONDS).getBody().readUtf8());
    }

    private static String expectedAuthorization(RecordedRequest recorded) {
        var resigned = new SigV4Request(
                recorded.getMethod(),
                recorded.getHeader("Host"),
                recorded.getPath(),
                "",
                Map.of("Content-Type", recorded.getHeader("Content-Type")),
                recorded.getBody().clone().readByteArray());
        return SigV4Signer.sign(resigned, CREDENTIALS, new SigV4Scope("us-east-1", "bedrock"), NOW).get("Authorization");
    }

    @Test
    void callsTheConverseEndpointOfANonAnthropicModelWithASignedRequest() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(request(false));

        RecordedRequest recorded = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getPath()).isEqualTo("/model/meta.llama3-3-70b-instruct-v1%3A0/converse");
        assertThat(recorded.getHeader("Authorization")).isEqualTo(expectedAuthorization(recorded));
        assertThat(recorded.getHeader("Authorization"))
                .startsWith("AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20261130/us-east-1/bedrock/aws4_request, ");
        assertThat(recorded.getHeader("X-Amz-Security-Token")).isEqualTo("session-token");
    }

    @Test
    void sendsSystemPromptsAndMessagesInTheConverseShape() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(request(false));

        JsonNode body = sentBody();
        assertThat(body.get("system")).isEqualTo(JSON.readTree("""
                [{"text":"Be brief."}]"""));
        assertThat(body.get("messages")).isEqualTo(JSON.readTree("""
                [{"role":"user","content":[{"text":"hi"}]}]"""));
        assertThat(body.has("model")).isFalse();
        assertThat(body.has("inferenceConfig")).isFalse();
        assertThat(body.has("toolConfig")).isFalse();
    }

    @Test
    void mapsTemperatureAndGenerationOptionsToTheInferenceConfig() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(new ChatCompletionRequest(MODEL_ID, List.of(new ChatMessage("user", "hi")), false, 0.3, List.of(), null, null,
                new GenerationOptions(256, List.of("END", "STOP"), 0.9, null, null)));

        assertThat(sentBody().get("inferenceConfig")).isEqualTo(JSON.readTree("""
                {"maxTokens":256,"temperature":0.3,"topP":0.9,"stopSequences":["END","STOP"]}"""));
    }

    @Test
    void translatesToolDefinitionsAndARequiredToolChoiceIntoTheToolConfig() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(new ChatCompletionRequest(MODEL_ID, List.of(new ChatMessage("user", "time?")), false, null, List.of(TIME_TOOL), "\"required\""));

        assertThat(sentBody().get("toolConfig")).isEqualTo(JSON.readTree("""
                {"tools":[{"toolSpec":{"name":"get_time","description":"Current time",
                  "inputSchema":{"json":{"type":"object","properties":{"tz":{"type":"string"}}}}}}],
                 "toolChoice":{"any":{}}}"""));
    }

    @Test
    void translatesAutoAndNamedToolChoicesAndDefaultsAMissingSchema() throws InterruptedException {
        String bare = """
                {"type":"function","function":{"name":"ping"}}""";
        server.enqueue(successResponse());
        server.enqueue(successResponse());

        adapter.invoke(new ChatCompletionRequest(MODEL_ID, List.of(new ChatMessage("user", "x")), false, null, List.of(bare), "\"auto\""));
        adapter.invoke(new ChatCompletionRequest(MODEL_ID, List.of(new ChatMessage("user", "x")), false, null, List.of(bare),
                "{\"type\":\"function\",\"function\":{\"name\":\"ping\"}}"));

        JsonNode auto = sentBody().get("toolConfig");
        assertThat(auto.get("toolChoice")).isEqualTo(JSON.readTree("{\"auto\":{}}"));
        assertThat(auto.at("/tools/0/toolSpec")).isEqualTo(JSON.readTree("""
                {"name":"ping","inputSchema":{"json":{"type":"object","properties":{}}}}"""));
        assertThat(sentBody().at("/toolConfig/toolChoice")).isEqualTo(JSON.readTree("{\"tool\":{\"name\":\"ping\"}}"));
    }

    @Test
    void replaysToolCallsAndMergesConsecutiveToolResultsIntoOneUserTurn() throws InterruptedException {
        server.enqueue(successResponse());
        var conversation = List.of(
                new ChatMessage("user", "time in two zones?"),
                new ChatMessage("assistant", "Checking.", List.of(
                        new ToolCall("call_1", "function", "get_time", "{\"tz\":\"UTC\"}"),
                        new ToolCall("call_2", "function", "get_time", "{\"tz\":\"IST\"}")), null),
                new ChatMessage("tool", "09:00", List.of(), "call_1"),
                new ChatMessage("tool", "14:30", List.of(), "call_2"));

        adapter.invoke(new ChatCompletionRequest(MODEL_ID, conversation, false, null, List.of(TIME_TOOL), null));

        assertThat(sentBody().get("messages")).isEqualTo(JSON.readTree("""
                [{"role":"user","content":[{"text":"time in two zones?"}]},
                 {"role":"assistant","content":[{"text":"Checking."},
                   {"toolUse":{"toolUseId":"call_1","name":"get_time","input":{"tz":"UTC"}}},
                   {"toolUse":{"toolUseId":"call_2","name":"get_time","input":{"tz":"IST"}}}]},
                 {"role":"user","content":[
                   {"toolResult":{"toolUseId":"call_1","content":[{"text":"09:00"}]}},
                   {"toolResult":{"toolUseId":"call_2","content":[{"text":"14:30"}]}}]}]"""));
    }

    @Test
    void returnsToolCallsFromTheResponseWithTheToolCallsFinishReason() {
        server.enqueue(jsonResponse(200, """
                {"output":{"message":{"role":"assistant","content":[
                   {"toolUse":{"toolUseId":"tooluse_1","name":"get_time","input":{"tz":"UTC"}}}]}},
                 "stopReason":"tool_use",
                 "usage":{"inputTokens":20,"outputTokens":9,"totalTokens":29}}
                """));

        var completion = (ProviderResponse.Completion) adapter.invoke(
                new ChatCompletionRequest(MODEL_ID, List.of(new ChatMessage("user", "time?")), false, null, List.of(TIME_TOOL), null));

        var choice = completion.response().choices().getFirst();
        assertThat(choice.finishReason()).isEqualTo("tool_calls");
        assertThat(choice.message().content()).isEmpty();
        assertThat(choice.message().toolCalls()).containsExactly(new ToolCall("tooluse_1", "function", "get_time", "{\"tz\":\"UTC\"}"));
        assertThat(completion.response().model()).isEqualTo(MODEL_ID);
    }

    @Test
    void mapsStopReasonsToOpenAiFinishReasons() {
        server.enqueue(jsonResponse(200, """
                {"output":{"message":{"role":"assistant","content":[{"text":"cut"}]}},"stopReason":"max_tokens","usage":{"inputTokens":1,"outputTokens":1}}
                """));
        server.enqueue(jsonResponse(200, """
                {"output":{"message":{"role":"assistant","content":[{"text":"blocked"}]}},"stopReason":"content_filtered","usage":{"inputTokens":1,"outputTokens":1}}
                """));

        var length = (ProviderResponse.Completion) adapter.invoke(request(false));
        var filtered = (ProviderResponse.Completion) adapter.invoke(request(false));

        assertThat(length.response().choices().getFirst().finishReason()).isEqualTo("length");
        assertThat(filtered.response().choices().getFirst().finishReason()).isEqualTo("content_filter");
    }

    @Test
    void reportsUsageIncludingPromptCacheReadsAndWrites() {
        server.enqueue(jsonResponse(200, """
                {"output":{"message":{"role":"assistant","content":[{"text":"ok"}]}},"stopReason":"end_turn",
                 "usage":{"inputTokens":10,"outputTokens":5,"totalTokens":115,"cacheReadInputTokens":80,"cacheWriteInputTokens":20}}
                """));

        var completion = (ProviderResponse.Completion) adapter.invoke(request(false));

        assertThat(completion.response().usage()).isEqualTo(Usage.withCache(10, 5, 20, 80));
    }

    @Test
    void streamsFromTheConverseStreamEndpointWithASignedRequest() throws InterruptedException {
        server.enqueue(streamingResponse());

        streamed(request(true));

        RecordedRequest recorded = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getPath()).isEqualTo("/model/meta.llama3-3-70b-instruct-v1%3A0/converse-stream");
        assertThat(recorded.getHeader("Authorization")).isEqualTo(expectedAuthorization(recorded));
        assertThat(JSON.readTree(recorded.getBody().readUtf8()).has("stream")).isFalse();
    }

    @Test
    void streamsTextReassembledFromFramesSplitAcrossNetworkReads() {
        server.enqueue(streamingResponse().throttleBody(7, 1, TimeUnit.MILLISECONDS));

        var chunks = streamed(request(true));

        assertThat(chunks).extracting(ProviderResponse.StreamChunk::deltaContent).containsExactly("Hello ", "from Llama", "");
        assertThat(chunks.getLast().finishReason()).isEqualTo("stop");
    }

    @Test
    void streamsToolCallsAsIndexedDeltasWithCacheAwareUsageOnTheLastChunk() {
        server.enqueue(eventStream(EventStreamFrames.concat(
                EventStreamFrames.event("messageStart", "{\"role\":\"assistant\"}"),
                EventStreamFrames.event("contentBlockDelta", """
                        {"contentBlockIndex":0,"delta":{"text":"Let me check."}}"""),
                EventStreamFrames.event("contentBlockStop", "{\"contentBlockIndex\":0}"),
                EventStreamFrames.event("contentBlockStart", """
                        {"contentBlockIndex":1,"start":{"toolUse":{"toolUseId":"tooluse_1","name":"get_time"}}}"""),
                EventStreamFrames.event("contentBlockDelta", """
                        {"contentBlockIndex":1,"delta":{"toolUse":{"input":"{\\"tz\\":"}}}"""),
                EventStreamFrames.event("contentBlockDelta", """
                        {"contentBlockIndex":1,"delta":{"toolUse":{"input":"\\"UTC\\"}"}}}"""),
                EventStreamFrames.event("contentBlockStop", "{\"contentBlockIndex\":1}"),
                EventStreamFrames.event("contentBlockStart", """
                        {"contentBlockIndex":2,"start":{"toolUse":{"toolUseId":"tooluse_2","name":"get_date"}}}"""),
                EventStreamFrames.event("contentBlockDelta", """
                        {"contentBlockIndex":2,"delta":{"toolUse":{"input":"{}"}}}"""),
                EventStreamFrames.event("messageStop", "{\"stopReason\":\"tool_use\"}"),
                EventStreamFrames.event("metadata", """
                        {"usage":{"inputTokens":10,"outputTokens":5,"totalTokens":115,"cacheReadInputTokens":80,"cacheWriteInputTokens":20}}"""))));

        var chunks = streamed(new ChatCompletionRequest(MODEL_ID, List.of(new ChatMessage("user", "time?")), true, null, List.of(TIME_TOOL), null));

        assertThat(chunks).flatExtracting(ProviderResponse.StreamChunk::toolCallDeltas).containsExactly(
                new ToolCallDelta(0, "tooluse_1", "get_time", ""),
                new ToolCallDelta(0, null, null, "{\"tz\":"),
                new ToolCallDelta(0, null, null, "\"UTC\"}"),
                new ToolCallDelta(1, "tooluse_2", "get_date", ""),
                new ToolCallDelta(1, null, null, "{}"));
        assertThat(chunks.getFirst().deltaContent()).isEqualTo("Let me check.");
        assertThat(chunks.getLast().last()).isTrue();
        assertThat(chunks.getLast().finishReason()).isEqualTo("tool_calls");
        assertThat(chunks.getLast().usage()).isEqualTo(Usage.withCache(10, 5, 20, 80));
        assertThat(chunks).extracting(ProviderResponse.StreamChunk::index)
                .containsExactlyElementsOf(java.util.stream.IntStream.range(0, chunks.size()).boxed().toList());
    }

    @Test
    void reportsAThrottlingExceptionMidStreamAsARetryableRateLimit() {
        server.enqueue(eventStream(EventStreamFrames.concat(
                EventStreamFrames.event("contentBlockDelta", """
                        {"contentBlockIndex":0,"delta":{"text":"Hel"}}"""),
                EventStreamFrames.exception("throttlingException", "Too many tokens"))));

        var error = (ProviderStreamException) streamFailure(adapter, request(true));

        assertThat(error.httpStatus()).isEqualTo(429);
        assertThat(error.retryable()).isTrue();
        assertThat(error.getMessage()).contains("Too many tokens");
    }

    @Test
    void failsTerminallyWithoutCallingAwsWhenNoCredentialsAreConfigured() {
        var unconfigured = adapter(server.url("/").toString(), null);

        var result = (ProviderResponse.ProviderError) unconfigured.invoke(request(false));
        var streamError = (ProviderStreamException) streamFailure(unconfigured, request(true));

        assertThat(result.httpStatus()).isEqualTo(401);
        assertThat(result.errorCode()).isEqualTo("provider_credentials_missing");
        assertThat(result.retryable()).isFalse();
        assertThat(streamError.httpStatus()).isEqualTo(401);
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void treatsAnAccessDeniedResponseAsTerminal() {
        server.enqueue(jsonResponse(403, """
                {"message": "You don't have access to the model with the specified model ID."}
                """));

        var result = (ProviderResponse.ProviderError) adapter.invoke(request(false));

        assertThat(result.httpStatus()).isEqualTo(403);
        assertThat(result.retryable()).isFalse();
    }

    private void assertRefusedWithoutCallingAws(ChatCompletionRequest request, String errorCode, String mentioning) {
        var result = adapter.invoke(request);
        var streamError = (ProviderStreamException) streamFailure(adapter, request);

        assertThat(result).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.httpStatus()).isEqualTo(400);
            assertThat(error.retryable()).isFalse();
            assertThat(error.errorCode()).isEqualTo(errorCode);
            assertThat(error.message()).contains(mentioning);
        });
        assertThat(streamError.httpStatus()).isEqualTo(400);
        assertThat(streamError.errorCode()).isEqualTo(errorCode);
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void refusesAJsonResponseFormat() {
        assertRefusedWithoutCallingAws(new ChatCompletionRequest(MODEL_ID, List.of(new ChatMessage("user", "hi")), false, null, List.of(), null,
                null, GenerationOptions.NONE, new ResponseFormat.JsonObject()), "response_format_not_supported", "response_format");
    }

    @Test
    void refusesExtendedThinking() {
        assertRefusedWithoutCallingAws(new ChatCompletionRequest(MODEL_ID, List.of(new ChatMessage("user", "hi")), false, null, List.of(), null,
                new ThinkingConfig(2048)), "unsupported_parameter", "thinking");
    }

    @Test
    void refusesTopKAndSeedWhichConverseCannotCarryForEveryModel() {
        assertRefusedWithoutCallingAws(withOptions(new GenerationOptions(null, List.of(), null, 40, null)), "unsupported_parameter", "top_k");
        assertRefusedWithoutCallingAws(withOptions(new GenerationOptions(null, List.of(), null, null, 7L)), "unsupported_parameter", "seed");
    }

    @Test
    void refusesAToolChoiceOfNoneWhichConverseCannotExpress() {
        assertRefusedWithoutCallingAws(new ChatCompletionRequest(MODEL_ID, List.of(new ChatMessage("user", "hi")), false, null,
                List.of(TIME_TOOL), "\"none\""), "tool_choice_not_supported", "tool_choice");
    }

    @Override
    protected List<Attachment> refusedAttachments() {
        return List.of(Attachment.fromUrl(Attachment.Kind.IMAGE, "https://example.com/cat.png"), Attachment.fromUrl(Attachment.Kind.DOCUMENT, "https://example.com/report.pdf"));
    }

    @Test
    void sendsInlineImagesAndDocumentsAsConverseBlocks() throws InterruptedException {
        server.enqueue(successResponse());
        var pdf = Attachment.inline(Attachment.Kind.DOCUMENT, "application/pdf", "JVBERi0xLjQ=");

        adapter.invoke(new ChatCompletionRequest("amazon.nova-pro-v1:0",
                List.of(new ChatMessage("user", "describe").withAttachments(List.of(INLINE_PNG, pdf))), false));

        var content = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(server.takeRequest(5, TimeUnit.SECONDS).getBody().readUtf8())
                .path("messages").get(0).path("content");
        assertThat(content.get(0).path("image").path("format").asString()).isEqualTo("png");
        assertThat(content.get(0).path("image").path("source").path("bytes").asString()).isEqualTo(INLINE_PNG.data());
        assertThat(content.get(1).path("document").path("format").asString()).isEqualTo("pdf");
        assertThat(content.get(1).path("document").path("name").asString()).isNotBlank();
        assertThat(content.get(2).path("text").asString()).isEqualTo("describe");
    }
}
