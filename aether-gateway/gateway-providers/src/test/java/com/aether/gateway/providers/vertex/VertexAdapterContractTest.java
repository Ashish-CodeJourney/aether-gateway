package com.aether.gateway.providers.vertex;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.CacheControl;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.ProviderAdapterContractTest;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class VertexAdapterContractTest extends ProviderAdapterContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MODEL = "claude-sonnet-4-5@20250929";
    private static final String MODEL_PATH = "/v1/projects/acme-prod/locations/us-east5/publishers/anthropic/models/claude-sonnet-4-5@20250929";

    private final AtomicInteger tokenStatus = new AtomicInteger(200);
    private final MockWebServer tokenServer = startedTokenServer();

    private MockWebServer startedTokenServer() {
        try {
            var server = new MockWebServer();
            server.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    return new MockResponse().setResponseCode(tokenStatus.get()).setHeader("Content-Type", "application/json")
                            .setBody("{\"access_token\":\"ya29.vertex-token\",\"expires_in\":3599,\"token_type\":\"Bearer\"}");
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterEach
    void stopTokenServer() throws IOException {
        tokenServer.shutdown();
    }

    @Override
    protected ProviderAdapter createAdapter(String baseUrl) {
        var key = ServiceAccountKey.parse(ServiceAccountFixtures.json(tokenServer.url("/token").toString()));
        return adapter(baseUrl, new ServiceAccountTokenSource(key, Clock.systemUTC(), RestClient.builder()));
    }

    private static VertexAdapter adapter(String baseUrl, AccessTokens tokens) {
        return new VertexAdapter(
                new VertexSettings("vertex-test", baseUrl, "acme-prod", "us-east5", 4096),
                tokens,
                RestClient.builder(),
                WebClient.builder());
    }

    @Override
    protected MockResponse successResponse() {
        return jsonResponse(200, """
                {
                  "id": "msg_vrtx_01",
                  "type": "message",
                  "role": "assistant",
                  "model": "claude-sonnet-4-5-20250929",
                  "content": [{"type": "text", "text": "Hello from Vertex"}],
                  "stop_reason": "end_turn",
                  "usage": {"input_tokens": 6, "output_tokens": 3}
                }
                """);
    }

    @Override
    protected String expectedSuccessContent() {
        return "Hello from Vertex";
    }

    @Override
    protected MockResponse rateLimitResponse() {
        return jsonResponse(429, """
                {"error": {"code": 429, "message": "Quota exceeded", "status": "RESOURCE_EXHAUSTED"}}
                """);
    }

    @Override
    protected MockResponse serverErrorResponse() {
        return jsonResponse(503, """
                {"error": {"code": 503, "message": "The service is currently unavailable.", "status": "UNAVAILABLE"}}
                """);
    }

    @Override
    protected MockResponse streamingResponse() {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream").setBody("""
                event: message_start
                data: {"type":"message_start","message":{"id":"msg_vrtx_01","type":"message","role":"assistant","model":"claude-sonnet-4-5-20250929","content":[],"stop_reason":null,"usage":{"input_tokens":6,"output_tokens":1}}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello "}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"from Vertex"}}

                event: message_delta
                data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":3}}

                event: message_stop
                data: {"type":"message_stop"}

                """);
    }

    @Override
    protected String expectedStreamedContent() {
        return "Hello from Vertex";
    }

    @Override
    protected Usage expectedStreamedUsage() {
        return Usage.of(6, 3);
    }

    private static ChatCompletionRequest request(boolean stream) {
        return new ChatCompletionRequest(MODEL, List.of(new ChatMessage("user", "hi")), stream);
    }

    private static Throwable streamFailure(ProviderAdapter target) {
        return JdkFlowAdapter.flowPublisherToFlux(target.invokeStreaming(request(true)))
                .then()
                .map(ignored -> (Throwable) new AssertionError("stream completed without an error"))
                .onErrorResume(Mono::just)
                .block(Duration.ofSeconds(10));
    }

    @Test
    void callsRawPredictOnThePublisherModelWithABearerTokenAndTheVertexAnthropicVersion() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(request(false));

        RecordedRequest recorded = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getPath()).isEqualTo(MODEL_PATH + ":rawPredict");
        assertThat(recorded.getHeader("Authorization")).isEqualTo("Bearer ya29.vertex-token");
        JsonNode body = JSON.readTree(recorded.getBody().readUtf8());
        assertThat(body.get("anthropic_version").asString()).isEqualTo("vertex-2023-10-16");
        assertThat(body.get("max_tokens").asInt()).isEqualTo(4096);
        assertThat(body.has("model")).isFalse();
        assertThat(recorded.getHeader("x-api-key")).isNull();
    }

    @Test
    void streamsFromStreamRawPredictWithTheStreamFlagSet() throws InterruptedException {
        server.enqueue(streamingResponse());

        JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(request(true))).collectList().block(Duration.ofSeconds(10));

        RecordedRequest recorded = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getPath()).isEqualTo(MODEL_PATH + ":streamRawPredict");
        assertThat(recorded.getHeader("Authorization")).isEqualTo("Bearer ya29.vertex-token");
        JsonNode body = JSON.readTree(recorded.getBody().readUtf8());
        assertThat(body.get("anthropic_version").asString()).isEqualTo("vertex-2023-10-16");
        assertThat(body.get("stream").asBoolean()).isTrue();
        assertThat(body.has("model")).isFalse();
    }

    @Test
    void forwardsExtendedThinkingAndCacheControlThroughTheSharedAnthropicTranslation() throws InterruptedException {
        server.enqueue(successResponse());
        var cachedSystem = new ChatMessage("system", "You are terse.").withCacheControl(CacheControl.EPHEMERAL);
        var request = new ChatCompletionRequest(
                MODEL, List.of(cachedSystem, new ChatMessage("user", "hi")), false, null, List.of(), null, new ThinkingConfig(2048));

        adapter.invoke(request);

        JsonNode body = JSON.readTree(server.takeRequest(5, TimeUnit.SECONDS).getBody().readUtf8());
        assertThat(body.get("thinking").get("type").asString()).isEqualTo("enabled");
        assertThat(body.get("thinking").get("budget_tokens").asInt()).isEqualTo(2048);
        assertThat(body.get("max_tokens").asInt()).isEqualTo(4096 + 2048);
        assertThat(body.get("system").get(0).get("cache_control").get("type").asString()).isEqualTo("ephemeral");
    }

    @Test
    void mintsOneTokenAndReusesItAcrossRequests() {
        server.enqueue(successResponse());
        server.enqueue(successResponse());

        adapter.invoke(request(false));
        adapter.invoke(request(false));

        assertThat(tokenServer.getRequestCount()).isEqualTo(1);
    }

    @Test
    void reportsARejectedServiceAccountAsRefusedCredentialsSoTheChainMovesOnWithoutCallingVertex() {
        tokenStatus.set(400);

        var result = (ProviderResponse.ProviderError) adapter.invoke(request(false));

        assertThat(result.retryable()).isTrue();
        assertThat(result.httpStatus()).isEqualTo(401);
        assertThat(result.errorCode()).isEqualTo("provider_auth_failed");
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void reportsAnUnavailableTokenEndpointAsRetryable() {
        tokenStatus.set(503);

        var result = (ProviderResponse.ProviderError) adapter.invoke(request(false));

        assertThat(result.retryable()).isTrue();
        assertThat(result.httpStatus()).isEqualTo(502);
    }

    @Test
    void reportsATokenFailureOnAStreamAsAProviderStreamException() {
        tokenStatus.set(400);

        var error = (ProviderStreamException) streamFailure(adapter);

        assertThat(error.httpStatus()).isEqualTo(401);
        assertThat(error.retryable()).isTrue();
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void failsTerminallyWhenTheDefaultCredentialChainFindsNothing() {
        var empty = adapter(server.url("/").toString(), () -> {
            throw new com.aether.gateway.providers.cloudauth.NoCloudCredentialsException("no Google credentials found");
        });

        var result = (ProviderResponse.ProviderError) empty.invoke(request(false));

        assertThat(result.errorCode()).isEqualTo("provider_credentials_missing");
        assertThat(result.httpStatus()).isEqualTo(401);
        assertThat(result.retryable()).isFalse();
    }

    @Test
    void reportsAnUnreadableCredentialSourceAsARetryableAuthFailure() {
        var broken = adapter(server.url("/").toString(), () -> {
            throw new java.io.UncheckedIOException(new java.io.IOException("token file missing"));
        });

        var streamError = (ProviderStreamException) streamFailure(broken);

        assertThat(streamError.errorCode()).isEqualTo("provider_auth_unavailable");
        assertThat(streamError.httpStatus()).isEqualTo(502);
        assertThat(streamError.retryable()).isTrue();
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void failsTerminallyWhenNoServiceAccountIsConfigured() {
        var unconfigured = adapter(server.url("/").toString(), null);

        var result = (ProviderResponse.ProviderError) unconfigured.invoke(request(false));
        var streamError = (ProviderStreamException) streamFailure(unconfigured);

        assertThat(result.errorCode()).isEqualTo("provider_credentials_missing");
        assertThat(result.retryable()).isFalse();
        assertThat(streamError.httpStatus()).isEqualTo(401);
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void rejectsANonPositiveDefaultMaxTokens() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new VertexSettings("v", "https://x", "p", "r", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new VertexSettings("v", "https://x", "p", "r", 1).defaultMaxTokens()).isEqualTo(1);
    }

    @Test
    void treatsAPermissionDeniedResponseAsRefusedCredentialsSoTheChainMovesOn() {
        server.enqueue(jsonResponse(403, """
                {"error": {"code": 403, "message": "Permission denied", "status": "PERMISSION_DENIED"}}
                """));

        var result = (ProviderResponse.ProviderError) adapter.invoke(request(false));

        assertThat(result.httpStatus()).isEqualTo(403);
        assertThat(result.retryable()).isTrue();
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

    @Override
    protected List<Attachment> refusedAttachments() {
        return List.of(Attachment.fromUrl(Attachment.Kind.IMAGE, "https://example.com/cat.png"), Attachment.fromUrl(Attachment.Kind.DOCUMENT, "https://example.com/report.pdf"));
    }
}
