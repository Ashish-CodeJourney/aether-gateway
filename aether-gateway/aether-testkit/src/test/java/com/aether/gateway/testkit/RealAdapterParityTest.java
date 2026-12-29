package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.FailureClassifier;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The failures {@link MockLlm} simulates must be the ones a real adapter
 * hands the router, or a test would prove failover behaviour production
 * does not have. Each test here provokes a fault in the real
 * OpenAI-compatible adapter against a local socket and checks the mock's
 * simulation of it agrees on everything the router reads: the outcome
 * type, error code, status and retryability, and how many chunks arrived
 * first.
 */
@Execution(ExecutionMode.SAME_THREAD)
class RealAdapterParityTest {

    private static final String CHUNK =
            "data: {\"id\":\"1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
                    + "\"choices\":[{\"index\":0,\"delta\":{\"content\":\"word \"}}]}\n\n";

    private MockWebServer server;
    private ProviderAdapter real;

    @BeforeEach
    void startServer() throws IOException {
        server = new MockWebServer();
        server.start();
        real = new OpenAiCompatibleAdapter("real", server.url("/v1").toString(), "test-key", RestClient.builder(), WebClient.builder());
    }

    @AfterEach
    void stopServer() throws IOException {
        server.shutdown();
    }

    private static ChatCompletionRequest request() {
        return new ChatCompletionRequest("m", List.of(new ChatMessage("user", "hi")), false);
    }

    private record ChatFault(String errorCode, int httpStatus, boolean retryable, Optional<Duration> retryAfter) {
        ChatFault(String errorCode, int httpStatus, boolean retryable) {
            this(errorCode, httpStatus, retryable, Optional.empty());
        }

        static ChatFault of(ProviderResponse response) {
            assertThat(response).isInstanceOf(ProviderResponse.ProviderError.class);
            ProviderResponse.ProviderError error = (ProviderResponse.ProviderError) response;
            return new ChatFault(error.errorCode(), error.httpStatus(), error.retryable(), error.retryAfter());
        }
    }

    private record StreamFault(int chunksBefore, boolean providerFailure, String errorCode, int httpStatus, boolean retryable,
                               Optional<Duration> retryAfter) {
        StreamFault(int chunksBefore, boolean providerFailure, String errorCode, int httpStatus, boolean retryable) {
            this(chunksBefore, providerFailure, errorCode, httpStatus, retryable, Optional.empty());
        }

        static StreamFault of(StreamResult result) {
            Throwable error = result.error().orElseThrow();
            return error instanceof ProviderStreamException failure
                    ? new StreamFault(result.chunks().size(), true, failure.errorCode(), failure.httpStatus(), failure.retryable(), failure.retryAfter())
                    : new StreamFault(result.chunks().size(), false, null, 0, false);
        }
    }

    private ChatFault realChatFault(MockResponse response) {
        server.enqueue(response);
        return ChatFault.of(real.invoke(request()));
    }

    private StreamFault realStreamFault(MockResponse response) {
        server.enqueue(response);
        return StreamFault.of(StreamResult.of(real.invokeStreaming(request())));
    }

    private static ChatFault mockChatFault(Failure failure) {
        return ChatFault.of(MockLlm.named("mock").alwaysFails(failure).invoke(request()));
    }

    private static StreamFault mockStreamFault(Failure failure) {
        return StreamFault.of(StreamResult.of(MockLlm.named("mock").alwaysFails(failure).invokeStreaming(request())));
    }

    private static StreamFault mockStreamFault(Streaming streaming) {
        MockLlm mock = MockLlm.named("mock").alwaysReplies(Reply.text("word word word word").streamedAs(streaming));
        return StreamFault.of(StreamResult.of(mock.invokeStreaming(request())));
    }

    private static MockResponse status(int code) {
        return new MockResponse().setResponseCode(code).setBody("{}");
    }

    private static MockResponse eventStream(String body) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream").setBody(body);
    }

    @Test
    void rateLimited() {
        assertThat(mockChatFault(Failure.rateLimited())).isEqualTo(realChatFault(status(429)));
        assertThat(mockStreamFault(Failure.rateLimited())).isEqualTo(realStreamFault(status(429)));
    }

    @Test
    void rateLimitedWithAWaitTheProviderAskedFor() {
        Failure askedToWait = Failure.rateLimited(Duration.ofSeconds(7));

        assertThat(mockChatFault(askedToWait)).isEqualTo(realChatFault(status(429).setHeader("Retry-After", "7")))
                .extracting(ChatFault::retryAfter).isEqualTo(Optional.of(Duration.ofSeconds(7)));
        assertThat(mockStreamFault(askedToWait)).isEqualTo(realStreamFault(status(429).setHeader("Retry-After", "7")))
                .extracting(StreamFault::retryAfter).isEqualTo(Optional.of(Duration.ofSeconds(7)));
    }

    // #187: a 500 used to be terminal for a non-streamed call and retryable
    // for a stream. It is retryable for both.
    @Test
    void serverError() {
        assertThat(mockChatFault(Failure.serverError())).isEqualTo(realChatFault(status(500)))
                .isEqualTo(new ChatFault("provider_error", 500, true));
        assertThat(mockStreamFault(Failure.serverError())).isEqualTo(realStreamFault(status(500)))
                .isEqualTo(new StreamFault(0, true, "provider_error", 500, true));
    }

    // #187: every status follows the one rule in FailureClassifier, the same
    // for a non-streamed call and a stream.
    @ParameterizedTest
    @ValueSource(ints = {400, 404, 408, 422, 429, 499, 500, 502, 503, 504, 520, 529})
    void everyStatusIsClassifiedTheSameForBothKindsOfCall(int code) {
        boolean retryable = FailureClassifier.isRetryable(code);

        assertThat(mockChatFault(Failure.status(code))).isEqualTo(realChatFault(status(code)))
                .isEqualTo(new ChatFault("provider_error", code, retryable));
        assertThat(mockStreamFault(Failure.status(code))).isEqualTo(realStreamFault(status(code)))
                .isEqualTo(new StreamFault(0, true, "provider_error", code, retryable));
    }

    @Test
    void serviceUnavailable() {
        assertThat(mockChatFault(Failure.serviceUnavailable())).isEqualTo(realChatFault(status(503)));
        assertThat(mockStreamFault(Failure.serviceUnavailable())).isEqualTo(realStreamFault(status(503)));
    }

    @Test
    void gatewayTimeoutAndBadRequestStatuses() {
        assertThat(mockChatFault(Failure.status(504))).isEqualTo(realChatFault(status(504)));
        assertThat(mockStreamFault(Failure.status(504))).isEqualTo(realStreamFault(status(504)));
        assertThat(mockChatFault(Failure.status(400))).isEqualTo(realChatFault(status(400)));
        assertThat(mockStreamFault(Failure.status(400))).isEqualTo(realStreamFault(status(400)));
    }

    @Test
    void connectionResetBeforeAnyResponse() {
        MockResponse reset = new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST);

        assertThat(mockChatFault(Failure.connectionReset())).isEqualTo(realChatFault(reset));
        assertThat(mockStreamFault(Failure.connectionReset())).isEqualTo(realStreamFault(reset));
    }

    // #187: a timeout is a 504 provider_timeout, told apart from a provider
    // that cannot be reached.
    @Test
    void timeout() {
        MockResponse silence = new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE);
        Duration patience = Duration.ofMillis(300);
        HttpClient client = HttpClient.newHttpClient();
        var requestFactory = new JdkClientHttpRequestFactory(client);
        requestFactory.setReadTimeout(patience);
        var connector = new JdkClientHttpConnector(client);
        connector.setReadTimeout(patience);
        ProviderAdapter impatient = new OpenAiCompatibleAdapter("real", server.url("/v1").toString(), "test-key",
                RestClient.builder().requestFactory(requestFactory), WebClient.builder().clientConnector(connector));

        server.enqueue(silence);
        assertThat(mockChatFault(Failure.timeout(patience))).isEqualTo(ChatFault.of(impatient.invoke(request())))
                .isEqualTo(new ChatFault("provider_timeout", 504, true));
        server.enqueue(silence);
        assertThat(mockStreamFault(Failure.timeout(patience))).isEqualTo(StreamFault.of(StreamResult.of(impatient.invokeStreaming(request()))))
                .isEqualTo(new StreamFault(0, true, "provider_timeout", 504, true));
    }

    @Test
    void malformedResponseBody() {
        MockResponse notJson = new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("{not json");

        assertThat(mockChatFault(Failure.malformedResponse())).isEqualTo(realChatFault(notJson))
                .isEqualTo(new ChatFault("provider_invalid_response", 502, true));
    }

    // #187: an empty 200 body used to escape the adapter as a
    // NullPointerException. It is the same typed error as a malformed body.
    @Test
    void emptyResponseBody() {
        MockResponse empty = new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json");

        assertThat(mockChatFault(Failure.malformedResponse())).isEqualTo(realChatFault(empty));
    }

    // #187: used to be a raw Jackson exception that never failed over. It is
    // a typed, retryable provider error.
    @Test
    void malformedFirstStreamChunk() {
        assertThat(mockStreamFault(Failure.malformedResponse())).isEqualTo(realStreamFault(eventStream("data: {not json\n\n")))
                .isEqualTo(new StreamFault(0, true, "provider_invalid_response", 502, true));
    }

    // #187: as above; after the first chunk the router cannot fail over, so
    // the caller gets the typed error.
    @Test
    void malformedChunkAfterTheStreamStarted() {
        assertThat(mockStreamFault(Streaming.byWord().failAfter(1, Failure.malformedResponse())))
                .isEqualTo(realStreamFault(eventStream(CHUNK + "data: {not json\n\n")))
                .isEqualTo(new StreamFault(1, true, "provider_invalid_response", 502, true));
    }

    // #187: used to be ProviderStreamException(200, provider_error,
    // retryable=false). A connection lost mid-stream is a 502
    // provider_connection_lost.
    @Test
    void connectionLostAfterTheStreamStarted() {
        MockResponse cutShort = eventStream(CHUNK + CHUNK + CHUNK + CHUNK).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY);

        assertThat(mockStreamFault(Streaming.byWord().dropAfter(2))).isEqualTo(realStreamFault(cutShort))
                .isEqualTo(new StreamFault(2, true, "provider_connection_lost", 502, true));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void refusedCredentials(int code) {
        assertThat(mockChatFault(Failure.status(code))).isEqualTo(realChatFault(status(code)))
                .isEqualTo(new ChatFault("provider_auth_failed", code, true));
        assertThat(mockStreamFault(Failure.status(code))).isEqualTo(realStreamFault(status(code)));
        assertThat(mockChatFault(Failure.credentialsRefused())).isEqualTo(realChatFault(status(401)));
    }

    @Test
    void contentTheProviderFiltered() {
        MockResponse blocked = new MockResponse().setResponseCode(400).setHeader("Content-Type", "application/json")
                .setBody("{\"error\":{\"code\":\"content_filter\",\"message\":\"filtered\"}}");
        String blockedEnding = "data: {\"id\":\"1\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"content_filter\"}]}\n\n";

        assertThat(mockChatFault(Failure.contentFiltered())).isEqualTo(realChatFault(blocked))
                .isEqualTo(new ChatFault("content_filtered", 400, false));
        assertThat(mockStreamFault(Failure.contentFiltered())).isEqualTo(realStreamFault(blocked));
        assertThat(mockStreamFault(Streaming.byWord().failAfter(1, Failure.contentFiltered("violence"))))
                .isEqualTo(realStreamFault(eventStream(CHUNK + blockedEnding)))
                .isEqualTo(new StreamFault(1, true, "content_filtered", 400, false));
    }

    @Test
    void anErrorObjectInsideAStream() {
        String error = "data: {\"error\":{\"code\":503,\"message\":\"overloaded\"}}\n\n";

        assertThat(mockStreamFault(Failure.errorInStream(503))).isEqualTo(realStreamFault(eventStream(error)))
                .isEqualTo(new StreamFault(0, true, "provider_error", 503, true));
        assertThat(mockStreamFault(Streaming.byWord().failAfter(2, Failure.errorInStream(503))))
                .isEqualTo(realStreamFault(eventStream(CHUNK + CHUNK + error)))
                .isEqualTo(new StreamFault(2, true, "provider_error", 503, true));
    }

    @Test
    void aStreamThatEndsWithoutBeingComplete() {
        assertThat(mockStreamFault(Streaming.byWord().truncateAfter(2))).isEqualTo(realStreamFault(eventStream(CHUNK + CHUNK)))
                .isEqualTo(new StreamFault(2, true, "provider_connection_lost", 502, true));
        assertThat(mockStreamFault(Streaming.byWord().truncateAfter(0))).isEqualTo(realStreamFault(eventStream("")))
                .isEqualTo(new StreamFault(0, true, "provider_invalid_response", 502, true));
    }
}
