package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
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
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.util.List;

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

    private record ChatFault(String errorCode, int httpStatus, boolean retryable) {
        static ChatFault of(ProviderResponse response) {
            assertThat(response).isInstanceOf(ProviderResponse.ProviderError.class);
            ProviderResponse.ProviderError error = (ProviderResponse.ProviderError) response;
            return new ChatFault(error.errorCode(), error.httpStatus(), error.retryable());
        }
    }

    private record StreamFault(int chunksBefore, boolean providerFailure, String errorCode, int httpStatus, boolean retryable) {
        static StreamFault of(StreamResult result) {
            Throwable error = result.error().orElseThrow();
            return error instanceof ProviderStreamException failure
                    ? new StreamFault(result.chunks().size(), true, failure.errorCode(), failure.httpStatus(), failure.retryable())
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

    // #188: the adapter drops Retry-After, so parity holds with or without the
    // header. When #188 carries it on the provider error, assert it here and
    // on Failure.rateLimited().retryAfter(...).
    @Test
    void rateLimited() {
        assertThat(mockChatFault(Failure.rateLimited())).isEqualTo(realChatFault(status(429).setHeader("Retry-After", "1")));
        assertThat(mockStreamFault(Failure.rateLimited())).isEqualTo(realStreamFault(status(429)));
    }

    // #187: pins an inconsistency. A 500 is terminal for a non-streamed call
    // and retryable for a stream. When #187 makes it fail over for both, this
    // test fails until Failure's status mapping is flipped to match.
    @Test
    void serverError() {
        assertThat(mockChatFault(Failure.serverError())).isEqualTo(realChatFault(status(500)));
        assertThat(mockStreamFault(Failure.serverError())).isEqualTo(realStreamFault(status(500)));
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

    @Test
    void malformedResponseBody() {
        MockResponse notJson = new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("{not json");

        assertThat(mockChatFault(Failure.malformedResponse())).isEqualTo(realChatFault(notJson));
    }

    // #187: pins a raw Jackson exception that never fails over. When #187
    // turns it into a typed, retryable provider error, flip Failure's
    // malformed-stream mapping (MalformedStreamException) to match.
    @Test
    void malformedFirstStreamChunk() {
        assertThat(mockStreamFault(Failure.malformedResponse())).isEqualTo(realStreamFault(eventStream("data: {not json\n\n")));
    }

    // #187: as above, a raw Jackson exception; expected to become a typed
    // provider error.
    @Test
    void malformedChunkAfterTheStreamStarted() {
        assertThat(mockStreamFault(Streaming.byWord().failAfter(1, Failure.malformedResponse())))
                .isEqualTo(realStreamFault(eventStream(CHUNK + "data: {not json\n\n")));
    }

    // #187: pins ProviderStreamException(200, provider_error, retryable=false)
    // for a connection lost mid-stream; expected to get a truthful status
    // and error code.
    @Test
    void connectionLostAfterTheStreamStarted() {
        MockResponse cutShort = eventStream(CHUNK + CHUNK + CHUNK + CHUNK).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY);

        assertThat(mockStreamFault(Streaming.byWord().dropAfter(2))).isEqualTo(realStreamFault(cutShort));
    }
}
