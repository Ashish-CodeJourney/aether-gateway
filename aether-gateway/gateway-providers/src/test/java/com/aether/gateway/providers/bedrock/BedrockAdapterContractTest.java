package com.aether.gateway.providers.bedrock;

import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.AwsCredentialsProvider;
import com.aether.gateway.core.sigv4.SigV4Signer;
import com.aether.gateway.core.sigv4.SigV4Request;
import com.aether.gateway.core.sigv4.SigV4Scope;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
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

class BedrockAdapterContractTest extends ProviderAdapterContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-11-30T09:15:30Z");
    private static final AwsCredentials CREDENTIALS =
            new AwsCredentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", "session-token");
    private static final String MODEL_ID = "anthropic.claude-sonnet-4-5-20250929-v1:0";

    @Override
    protected ProviderAdapter createAdapter(String baseUrl) {
        return adapter(baseUrl, CREDENTIALS);
    }

    private static BedrockAdapter adapter(String baseUrl, AwsCredentials credentials) {
        return adapter(baseUrl, AwsCredentialsProvider.fixed(credentials));
    }

    private static BedrockAdapter adapter(String baseUrl, AwsCredentialsProvider credentials) {
        return new BedrockAdapter(
                new BedrockSettings("bedrock-test", baseUrl, "us-east-1", credentials, 4096),
                Clock.fixed(NOW, ZoneOffset.UTC),
                RestClient.builder(),
                WebClient.builder());
    }

    @Override
    protected MockResponse successResponse() {
        return jsonResponse(200, """
                {
                  "id": "msg_bdrk_01",
                  "type": "message",
                  "role": "assistant",
                  "model": "claude-sonnet-4-5-20250929",
                  "content": [{"type": "text", "text": "Hello from Bedrock"}],
                  "stop_reason": "end_turn",
                  "usage": {"input_tokens": 7, "output_tokens": 4}
                }
                """);
    }

    @Override
    protected String expectedSuccessContent() {
        return "Hello from Bedrock";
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
                EventStreamFrames.chunk("""
                        {"type":"message_start","message":{"id":"msg_bdrk_01","type":"message","role":"assistant","model":"claude-sonnet-4-5-20250929","content":[],"stop_reason":null,"usage":{"input_tokens":7,"output_tokens":1}}}"""),
                EventStreamFrames.chunk("""
                        {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}"""),
                EventStreamFrames.chunk("""
                        {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello "}}"""),
                EventStreamFrames.chunk("""
                        {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"from Bedrock"}}"""),
                EventStreamFrames.chunk("""
                        {"type":"content_block_stop","index":0}"""),
                EventStreamFrames.chunk("""
                        {"type":"message_delta","delta":{"stop_reason":"end_turn","stop_sequence":null},"usage":{"output_tokens":4}}"""),
                EventStreamFrames.chunk("""
                        {"type":"message_stop","amazon-bedrock-invocationMetrics":{"inputTokenCount":7,"outputTokenCount":4,"invocationLatency":512,"firstByteLatency":200}}""")));
    }

    private static MockResponse eventStream(byte[] frames) {
        return new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/vnd.amazon.eventstream")
                .setBody(new Buffer().write(frames));
    }

    @Override
    protected String expectedStreamedContent() {
        return "Hello from Bedrock";
    }

    @Override
    protected Usage expectedStreamedUsage() {
        return Usage.of(7, 4);
    }

    private static ChatCompletionRequest request(boolean stream) {
        return new ChatCompletionRequest(MODEL_ID, List.of(
                new ChatMessage("system", "Be brief."),
                new ChatMessage("user", "hi")), stream);
    }

    private List<ProviderResponse.StreamChunk> streamed(ProviderAdapter target) {
        return JdkFlowAdapter.flowPublisherToFlux(target.invokeStreaming(request(true)))
                .collectList()
                .block(Duration.ofSeconds(10));
    }

    private Throwable streamFailure() {
        return JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(request(true)))
                .then()
                .map(ignored -> (Throwable) new AssertionError("stream completed without an error"))
                .onErrorResume(Mono::just)
                .block(Duration.ofSeconds(10));
    }

    @Test
    void invokesTheModelByItsUrlEncodedIdWithTheBedrockAnthropicVersionInTheBody() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(request(false));

        RecordedRequest recorded = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getPath()).isEqualTo("/model/anthropic.claude-sonnet-4-5-20250929-v1%3A0/invoke");
        JsonNode body = JSON.readTree(recorded.getBody().readUtf8());
        assertThat(body.get("anthropic_version").asString()).isEqualTo("bedrock-2023-05-31");
        assertThat(body.get("max_tokens").asInt()).isEqualTo(4096);
        assertThat(body.get("system").asString()).isEqualTo("Be brief.");
        assertThat(body.has("model")).isFalse();
        assertThat(body.has("stream")).isFalse();
        assertThat(recorded.getHeader("x-api-key")).isNull();
    }

    @Test
    void signsExactlyTheRequestItSendsWithSigV4ForTheBedrockServiceInTheConfiguredRegion() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(request(false));

        RecordedRequest recorded = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getHeader("Authorization")).isEqualTo(expectedAuthorization(recorded));
        assertThat(recorded.getHeader("Authorization"))
                .startsWith("AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20261130/us-east-1/bedrock/aws4_request, ")
                .contains("SignedHeaders=content-type;host;x-amz-date;x-amz-security-token, ");
        assertThat(recorded.getHeader("X-Amz-Date")).isEqualTo("20261130T091530Z");
        assertThat(recorded.getHeader("X-Amz-Security-Token")).isEqualTo("session-token");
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
    void streamsFromTheResponseStreamEndpointWithASignedRequestAndNoStreamFlagInTheBody() throws InterruptedException {
        server.enqueue(streamingResponse());

        streamed(adapter);

        RecordedRequest recorded = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getPath()).isEqualTo("/model/anthropic.claude-sonnet-4-5-20250929-v1%3A0/invoke-with-response-stream");
        assertThat(recorded.getHeader("Authorization")).isEqualTo(expectedAuthorization(recorded));
        JsonNode body = JSON.readTree(recorded.getBody().readUtf8());
        assertThat(body.get("anthropic_version").asString()).isEqualTo("bedrock-2023-05-31");
        assertThat(body.has("stream")).isFalse();
        assertThat(body.has("model")).isFalse();
    }

    @Test
    void reassemblesEventStreamFramesThatArriveSplitAcrossNetworkReads() {
        server.enqueue(streamingResponse().throttleBody(7, 1, TimeUnit.MILLISECONDS));

        var chunks = streamed(adapter);

        assertThat(chunks).extracting(ProviderResponse.StreamChunk::deltaContent).containsExactly("Hello ", "from Bedrock", "");
        assertThat(chunks.getLast().finishReason()).isEqualTo("stop");
    }

    @Test
    void reportsAThrottlingExceptionMidStreamAsARetryableRateLimit() {
        server.enqueue(eventStream(EventStreamFrames.concat(
                EventStreamFrames.chunk("""
                        {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hel"}}"""),
                EventStreamFrames.exception("throttlingException", "Too many tokens"))));

        Throwable failure = streamFailure();

        assertThat(failure).isInstanceOf(ProviderStreamException.class);
        var error = (ProviderStreamException) failure;
        assertThat(error.httpStatus()).isEqualTo(429);
        assertThat(error.retryable()).isTrue();
        assertThat(error.getMessage()).contains("Too many tokens");
    }

    @Test
    void reportsAValidationExceptionMidStreamAsTerminal() {
        server.enqueue(eventStream(EventStreamFrames.exception("validationException", "bad input")));

        var error = (ProviderStreamException) streamFailure();

        assertThat(error.httpStatus()).isEqualTo(400);
        assertThat(error.retryable()).isFalse();
    }

    @Test
    void signsEachRequestWithTheCredentialsTheProviderCurrentlyResolves() throws InterruptedException {
        var rotation = new java.util.concurrent.atomic.AtomicInteger();
        var rotating = adapter(server.url("/").toString(), () -> java.util.Optional.of(
                new AwsCredentials("ASIAROTATED" + rotation.incrementAndGet(), "secret", "token")));
        server.enqueue(successResponse());
        server.enqueue(successResponse());

        rotating.invoke(request(false));
        rotating.invoke(request(false));

        assertThat(server.takeRequest(5, TimeUnit.SECONDS).getHeader("Authorization")).contains("Credential=ASIAROTATED1/");
        assertThat(server.takeRequest(5, TimeUnit.SECONDS).getHeader("Authorization")).contains("Credential=ASIAROTATED2/");
    }

    @Test
    void reportsAnUnreachableCredentialSourceAsARetryableAuthFailure() {
        var unreachable = adapter(server.url("/").toString(), () -> {
            throw new IllegalStateException("instance metadata unreachable");
        });

        var result = (ProviderResponse.ProviderError) unreachable.invoke(request(false));

        assertThat(result.httpStatus()).isEqualTo(502);
        assertThat(result.retryable()).isTrue();
        assertThat(result.errorCode()).isEqualTo("provider_auth_unavailable");
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void failsAStreamRetryablyWhenTheCredentialSourceIsUnreachable() {
        var unreachable = adapter(server.url("/").toString(), () -> {
            throw new IllegalStateException("instance metadata unreachable");
        });

        Throwable failure = JdkFlowAdapter.flowPublisherToFlux(unreachable.invokeStreaming(request(true)))
                .then()
                .map(ignored -> (Throwable) new AssertionError("stream completed without an error"))
                .onErrorResume(Mono::just)
                .block(Duration.ofSeconds(10));

        var error = (ProviderStreamException) failure;
        assertThat(error.httpStatus()).isEqualTo(502);
        assertThat(error.retryable()).isTrue();
        assertThat(error.errorCode()).isEqualTo("provider_auth_unavailable");
    }

    @Test
    void failsTerminallyWithoutCallingAwsWhenNoCredentialsAreConfigured() {
        var unconfigured = adapter(server.url("/").toString(), (AwsCredentials) null);

        var result = (ProviderResponse.ProviderError) unconfigured.invoke(request(false));

        assertThat(result.httpStatus()).isEqualTo(401);
        assertThat(result.retryable()).isFalse();
        assertThat(result.errorCode()).isEqualTo("provider_credentials_missing");
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void failsAStreamTerminallyWithoutCallingAwsWhenNoCredentialsAreConfigured() {
        var unconfigured = adapter(server.url("/").toString(), (AwsCredentials) null);

        Throwable failure = JdkFlowAdapter.flowPublisherToFlux(unconfigured.invokeStreaming(request(true)))
                .then()
                .map(ignored -> (Throwable) new AssertionError("stream completed without an error"))
                .onErrorResume(Mono::just)
                .block(Duration.ofSeconds(10));

        var error = (ProviderStreamException) failure;
        assertThat(error.httpStatus()).isEqualTo(401);
        assertThat(error.retryable()).isFalse();
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void treatsAnAccessDeniedResponseAsRefusedCredentialsSoTheChainMovesOn() {
        server.enqueue(jsonResponse(403, """
                {"message": "You don't have access to the model with the specified model ID."}
                """));

        var result = (ProviderResponse.ProviderError) adapter.invoke(request(false));

        assertThat(result.httpStatus()).isEqualTo(403);
        assertThat(result.retryable()).isTrue();
    }

    @Test
    void sharesTheAnthropicToolTranslation() throws InterruptedException {
        server.enqueue(successResponse());
        String tool = """
                {"type":"function","function":{"name":"get_time"}}""";

        adapter.invoke(new ChatCompletionRequest(MODEL_ID, List.of(new ChatMessage("user", "time?")), false, null, List.of(tool), "\"required\""));

        JsonNode body = JSON.readTree(server.takeRequest(5, TimeUnit.SECONDS).getBody().readUtf8());
        assertThat(body.get("tools")).isEqualTo(JSON.readTree("""
                [{"name":"get_time","input_schema":{"type":"object","properties":{}}}]"""));
        assertThat(body.get("tool_choice")).isEqualTo(JSON.readTree("{\"type\":\"any\"}"));
    }

    @Test
    void refusesAJsonResponseFormatCombinedWithExtendedThinking() {
        var request = new com.aether.gateway.core.domain.ChatCompletionRequest("claude", java.util.List.of(
                new com.aether.gateway.core.domain.ChatMessage("user", "hi")), false, null, java.util.List.of(), null,
                new com.aether.gateway.core.domain.ThinkingConfig(2048), com.aether.gateway.core.domain.GenerationOptions.NONE,
                new com.aether.gateway.core.domain.ResponseFormat.JsonObject());

        assertThat(adapter.invoke(request)).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.httpStatus()).isEqualTo(400);
            assertThat(error.errorCode()).isEqualTo("response_format_not_supported");
        });
    }

    @Test
    void countsInputTokensWithTheSignedCountTokensApiWrappingTheInvokeModelBody() throws InterruptedException {
        server.enqueue(jsonResponse(200, "{\"inputTokens\": 88}"));

        var count = adapter.countInputTokens(request(false));

        assertThat(count).hasValue(88);
        RecordedRequest recorded = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getPath()).isEqualTo("/model/anthropic.claude-sonnet-4-5-20250929-v1%3A0/count-tokens");
        assertThat(recorded.getHeader("Authorization")).startsWith("AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20261130/us-east-1/bedrock/aws4_request");
        JsonNode body = JSON.readTree(recorded.getBody().readUtf8());
        JsonNode invokeModelBody = JSON.readTree(java.util.Base64.getDecoder().decode(body.at("/input/invokeModel/body").asString()));
        assertThat(invokeModelBody.get("anthropic_version").asString()).isEqualTo("bedrock-2023-05-31");
        assertThat(invokeModelBody.get("system").asString()).isEqualTo("Be brief.");
    }

    @Test
    void reportsNoCountWithoutCallingAwsWhenNoCredentialsAreConfigured() {
        var unconfigured = adapter(server.url("/").toString(), (AwsCredentials) null);

        assertThat(unconfigured.countInputTokens(request(false))).isEmpty();
        assertThat(server.getRequestCount()).isZero();
    }

    @Override
    protected List<Attachment> refusedAttachments() {
        return List.of(Attachment.fromUrl(Attachment.Kind.IMAGE, "https://example.com/cat.png"), Attachment.fromUrl(Attachment.Kind.DOCUMENT, "https://example.com/report.pdf"));
    }
}
