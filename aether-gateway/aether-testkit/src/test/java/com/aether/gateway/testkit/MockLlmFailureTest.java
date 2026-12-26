package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Each simulated failure is expressed in the outcome a real adapter
 * gives the router: a {@code ProviderError} value for a chat call, a
 * failed stream for a streaming one. {@code RealAdapterParityTest} checks
 * these against a real adapter.
 */
class MockLlmFailureTest {

    private static ProviderResponse.ProviderError chatError(Failure failure) {
        ProviderResponse response = MockLlm.named("primary").alwaysFails(failure).invoke(Requests.user("hi"));
        assertThat(response).isInstanceOf(ProviderResponse.ProviderError.class);
        return (ProviderResponse.ProviderError) response;
    }

    private static Throwable streamError(Failure failure) {
        StreamResult result = StreamResult.of(MockLlm.named("primary").alwaysFails(failure).invokeStreaming(Requests.user("hi")));
        assertThat(result.chunks()).isEmpty();
        return result.error().orElseThrow();
    }

    private static void assertProviderStreamFailure(Throwable error, int status, String code, boolean retryable) {
        assertThat(error).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.httpStatus()).isEqualTo(status);
            assertThat(failure.errorCode()).isEqualTo(code);
            assertThat(failure.retryable()).isEqualTo(retryable);
        });
    }

    @Test
    void rateLimitedIsARetryable429() {
        ProviderResponse.ProviderError error = chatError(Failure.rateLimited());

        assertThat(error.errorCode()).isEqualTo("provider_error");
        assertThat(error.httpStatus()).isEqualTo(429);
        assertThat(error.retryable()).isTrue();
        assertThat(error.message()).isEqualTo("429 Too Many Requests: simulated by MockLlm \"primary\"");
        assertProviderStreamFailure(streamError(Failure.rateLimited()), 429, "provider_error", true);
    }

    @Test
    void retryAfterIsOnlyVisibleInTheMessageBecauseTheDomainErrorHasNoFieldForIt() {
        ProviderResponse.ProviderError error = chatError(Failure.rateLimited().retryAfter(Duration.ofSeconds(7)));

        assertThat(error.httpStatus()).isEqualTo(429);
        assertThat(error.message()).isEqualTo("429 Too Many Requests: simulated by MockLlm \"primary\" (Retry-After: 7s)");
    }

    @Test
    void serviceUnavailableIsARetryable503() {
        ProviderResponse.ProviderError error = chatError(Failure.serviceUnavailable());

        assertThat(error.errorCode()).isEqualTo("provider_error");
        assertThat(error.httpStatus()).isEqualTo(503);
        assertThat(error.retryable()).isTrue();
        assertProviderStreamFailure(streamError(Failure.serviceUnavailable()), 503, "provider_error", true);
    }

    @Test
    void serverErrorIsTerminalForChatButRetryableForAStreamAsTheRealAdaptersClassifyIt() {
        ProviderResponse.ProviderError error = chatError(Failure.serverError());

        assertThat(error.httpStatus()).isEqualTo(500);
        assertThat(error.retryable()).isFalse();
        assertProviderStreamFailure(streamError(Failure.serverError()), 500, "provider_error", true);
    }

    @Test
    void anyOtherStatusFollowsTheSameClassification() {
        assertThat(chatError(Failure.status(504)).retryable()).isTrue();
        assertThat(chatError(Failure.status(400)).retryable()).isFalse();
        assertThat(chatError(Failure.status(400)).message()).startsWith("400 Bad Request");
        assertProviderStreamFailure(streamError(Failure.status(400)), 400, "provider_error", false);
    }

    @Test
    void aStatusCanBeMarkedRetryableTheWayAnAdapterDoesForItsOwnProvider() {
        ProviderResponse.ProviderError overloaded = chatError(Failure.status(529).retryable(true));

        assertThat(overloaded.httpStatus()).isEqualTo(529);
        assertThat(overloaded.retryable()).isTrue();
    }

    @Test
    void rejectsAStatusThatIsNotAnError() {
        assertThatThrownBy(() -> Failure.status(200))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a failure status must be 400-599, got 200");
    }

    @Test
    void aTimeoutIsAnUnreachableProviderAfterTheTimeHasPassedOnTheVirtualClock() {
        MockLlm llm = MockLlm.named("primary").alwaysFails(Failure.timeout(Duration.ofSeconds(30)));
        Instant before = llm.clock().instant();

        ProviderResponse response = llm.invoke(Requests.user("hi"));

        assertThat(response).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.errorCode()).isEqualTo("provider_unreachable");
            assertThat(error.httpStatus()).isEqualTo(502);
            assertThat(error.retryable()).isTrue();
            assertThat(error.message()).contains("timed out after 30s");
        });
        assertThat(Duration.between(before, llm.clock().instant())).isEqualTo(Duration.ofSeconds(30));
        assertProviderStreamFailure(streamError(Failure.timeout(Duration.ofSeconds(30))), 502, "provider_unreachable", true);
    }

    @Test
    void aConnectionResetIsAnUnreachableProvider() {
        ProviderResponse.ProviderError error = chatError(Failure.connectionReset());

        assertThat(error.errorCode()).isEqualTo("provider_unreachable");
        assertThat(error.httpStatus()).isEqualTo(502);
        assertThat(error.retryable()).isTrue();
        assertThat(error.message()).contains("Connection reset");
        assertProviderStreamFailure(streamError(Failure.connectionReset()), 502, "provider_unreachable", true);
    }

    @Test
    void aMalformedChatResponseIsAnUnreachableProvider() {
        ProviderResponse.ProviderError error = chatError(Failure.malformedResponse());

        assertThat(error.errorCode()).isEqualTo("provider_unreachable");
        assertThat(error.httpStatus()).isEqualTo(502);
        assertThat(error.retryable()).isTrue();
        assertThat(error.message()).contains("Error while extracting response");
    }

    @Test
    void aMalformedStreamFailsWithAnErrorThatIsNotAProviderFailure() {
        Throwable error = streamError(Failure.malformedResponse());

        assertThat(error).isInstanceOf(MalformedStreamException.class).isNotInstanceOf(ProviderStreamException.class);
    }

    @Test
    void anyFailureCanTakeTimeBeforeItHappens() {
        MockLlm llm = MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable().after(Duration.ofMillis(250)));
        Instant before = llm.clock().instant();

        llm.invoke(Requests.user("hi"));

        assertThat(Duration.between(before, llm.clock().instant())).isEqualTo(Duration.ofMillis(250));
    }

    @Test
    void aFailureCanCarryItsOwnMessage() {
        assertThat(chatError(Failure.serviceUnavailable().message("model overloaded")).message())
                .isEqualTo("503 Service Unavailable: model overloaded");
    }
}
