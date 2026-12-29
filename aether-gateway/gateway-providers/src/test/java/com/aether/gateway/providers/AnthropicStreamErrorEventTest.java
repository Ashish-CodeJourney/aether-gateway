package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.UpstreamFailureFixtures.Fixture;
import com.aether.gateway.providers.UpstreamFailureFixtures.Wire;
import com.aether.gateway.providers.bedrock.EventStreamFrames;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Signal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Claude reports a failure that happens after it has answered 200 as an
 * {@code error} event inside the stream ("overloaded_error" is the common
 * one). Every adapter that speaks the Messages stream format - Anthropic,
 * Bedrock (InvokeModel) and Vertex (publisher: anthropic) - turns it into
 * the status Anthropic documents for that error type, so it follows the
 * same failover rule as the HTTP status would have.
 */
class AnthropicStreamErrorEventTest {

    private static final List<String> MESSAGES_STREAM_TYPES = List.of("anthropic", "bedrock", "vertex");

    private record ErrorType(String name, int status, boolean retryable) {

        boolean aboutTheCredentials() {
            return status == 401 || status == 403;
        }

        String code() {
            return aboutTheCredentials() ? "provider_auth_failed" : "provider_error";
        }
    }

    private static final List<ErrorType> ERROR_TYPES = List.of(
            new ErrorType("overloaded_error", 529, true),
            new ErrorType("rate_limit_error", 429, true),
            new ErrorType("api_error", 500, true),
            new ErrorType("timeout_error", 504, true),
            new ErrorType("invalid_request_error", 400, false),
            new ErrorType("authentication_error", 401, true),
            new ErrorType("permission_error", 403, true),
            new ErrorType("not_found_error", 404, false),
            new ErrorType("request_too_large", 413, false),
            new ErrorType("an_error_type_added_later", 500, true));

    static Stream<Arguments> everyErrorTypeOnEveryMessagesStreamAdapter() {
        return UpstreamFailureFixtures.all().stream()
                .filter(fixture -> MESSAGES_STREAM_TYPES.contains(fixture.type()))
                .flatMap(fixture -> ERROR_TYPES.stream().map(errorType -> Arguments.of(fixture, errorType)));
    }

    private static byte[] errorEvent(Fixture fixture, ErrorType errorType) {
        String json = "{\"type\":\"error\",\"error\":{\"type\":\"" + errorType.name() + "\",\"message\":\"upstream detail\"}}";
        return fixture.wire() == Wire.BEDROCK_EVENT_STREAM
                ? EventStreamFrames.chunk(json)
                : ("event: error\ndata: " + json + "\n\n").getBytes(StandardCharsets.UTF_8);
    }

    private static List<Signal<ProviderResponse.StreamChunk>> stream(Fixture fixture, byte[]... wireChunks) throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            Buffer body = new Buffer();
            for (byte[] chunk : wireChunks) {
                body.write(chunk);
            }
            server.enqueue(new MockResponse().setResponseCode(200).setHeader("Content-Type", fixture.wire().contentType()).setBody(body));
            server.start();
            String url = server.url("/").toString();
            ProviderAdapter adapter = fixture.adapter(url.substring(0, url.length() - 1), RestClient.builder(), WebClient.builder());
            var request = new ChatCompletionRequest(UpstreamFailureFixtures.MODEL, List.of(new ChatMessage("user", "hello")), true);
            return JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(request)).materialize().collectList().block(Duration.ofSeconds(10));
        }
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("everyErrorTypeOnEveryMessagesStreamAdapter")
    void anErrorEventBeforeAnyContentFailsTheStreamWithTheStatusOfItsErrorType(Fixture fixture, ErrorType errorType) throws IOException {
        var signals = stream(fixture, errorEvent(fixture, errorType));

        assertThat(signals).singleElement().satisfies(signal ->
                assertThat(signal.getThrowable()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
                    assertThat(failure.httpStatus()).isEqualTo(errorType.status());
                    assertThat(failure.errorCode()).isEqualTo(errorType.code());
                    assertThat(failure.retryable()).isEqualTo(errorType.retryable());
                    assertThat(failure.getMessage().equals(errorType.name() + ": upstream detail")).isEqualTo(!errorType.aboutTheCredentials());
                }));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("everyErrorTypeOnEveryMessagesStreamAdapter")
    void anErrorEventAfterContentEndsTheStreamWithThatFailureInsteadOfSilently(Fixture fixture, ErrorType errorType) throws IOException {
        var signals = stream(fixture, fixture.wire().chunk(), errorEvent(fixture, errorType));

        assertThat(signals).hasSize(2);
        assertThat(signals.get(0).get().deltaContent()).isEqualTo("Hello");
        assertThat(signals.get(1).getThrowable()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.httpStatus()).isEqualTo(errorType.status());
            assertThat(failure.retryable()).isEqualTo(errorType.retryable());
        });
    }
}
