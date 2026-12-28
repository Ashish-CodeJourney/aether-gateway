package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.UpstreamFailure;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * What {@link UpstreamFailures} makes of each thing an HTTP client can
 * throw. The stub-server cases in {@link UpstreamFailureContractTest}
 * prove the adapters end to end; these cover exception shapes a stub
 * cannot easily produce, such as another HTTP client's timeout type.
 */
class UpstreamFailuresTest {

    private static final URI URL = URI.create("https://provider.example/v1/chat/completions");

    private static WebClientResponseException okResponseWhoseBodyFailedWith(Throwable cause) {
        var failure = new WebClientResponseException(200, "OK", HttpHeaders.EMPTY, new byte[0], StandardCharsets.UTF_8);
        failure.initCause(cause);
        return failure;
    }

    private static HttpInputMessage emptyMessage() {
        return new HttpInputMessage() {
            @Override
            public InputStream getBody() {
                return InputStream.nullInputStream();
            }

            @Override
            public HttpHeaders getHeaders() {
                return HttpHeaders.EMPTY;
            }
        };
    }

    @Test
    void anErrorStatusFromTheBlockingClientKeepsItsStatusAndFollowsTheSharedRule() {
        assertThat(UpstreamFailures.classify(HttpClientErrorException.create(HttpStatus.NOT_FOUND, "Not Found", HttpHeaders.EMPTY, new byte[0], null)))
                .extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode, UpstreamFailure::retryable)
                .containsExactly(404, "provider_error", false);
        assertThat(UpstreamFailures.classify(HttpServerErrorException.create(HttpStatus.BAD_GATEWAY, "Bad Gateway", HttpHeaders.EMPTY, new byte[0], null)))
                .extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode, UpstreamFailure::retryable)
                .containsExactly(502, "provider_error", true);
    }

    @Test
    void anErrorStatusFromTheStreamingClientKeepsItsStatusAndFollowsTheSharedRule() {
        assertThat(UpstreamFailures.classify(WebClientResponseException.create(500, "Internal Server Error", HttpHeaders.EMPTY, new byte[0], null)))
                .extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode, UpstreamFailure::retryable)
                .containsExactly(500, "provider_error", true);
        assertThat(UpstreamFailures.classify(WebClientResponseException.create(422, "Unprocessable", HttpHeaders.EMPTY, new byte[0], null)))
                .extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode, UpstreamFailure::retryable)
                .containsExactly(422, "provider_error", false);
    }

    @Test
    void aSuccessfulStatusWhoseBodyBrokeOffIsAConnectionLostNeverA200() {
        UpstreamFailure failure = UpstreamFailures.classify(okResponseWhoseBodyFailedWith(new IOException("connection reset by peer")));

        assertThat(failure.httpStatus()).isEqualTo(502);
        assertThat(failure.errorCode()).isEqualTo("provider_connection_lost");
        assertThat(failure.retryable()).isTrue();
        assertThat(failure.message()).contains("connection reset by peer");
    }

    @Test
    void aSuccessfulStatusWhoseBodyIsNotWhatWasAskedForIsAnInvalidResponse() {
        UpstreamFailure failure = UpstreamFailures.classify(
                okResponseWhoseBodyFailedWith(new IllegalStateException("Content type 'text/html' not supported")));

        assertThat(failure.httpStatus()).isEqualTo(502);
        assertThat(failure.errorCode()).isEqualTo("provider_invalid_response");
        assertThat(failure.retryable()).isTrue();
    }

    @Test
    void aConnectionThatCouldNotBeMadeIsUnreachableOnEitherClient() {
        var blocking = new ResourceAccessException("I/O error on POST request", new ConnectException("Connection refused"));
        var streaming = new WebClientRequestException(new ConnectException("Connection refused"), HttpMethod.POST, URL, HttpHeaders.EMPTY);

        assertThat(UpstreamFailures.classify(blocking))
                .extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode, UpstreamFailure::retryable)
                .containsExactly(502, "provider_unreachable", true);
        assertThat(UpstreamFailures.classify(streaming))
                .extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode, UpstreamFailure::retryable)
                .containsExactly(502, "provider_unreachable", true);
    }

    @Test
    void aTimeoutIsAGatewayTimeoutWhicheverClientOrTimerRaisedIt() {
        var jdkClient = new ResourceAccessException("I/O error on POST request", new HttpTimeoutException("request timed out"));
        var socket = new ResourceAccessException("I/O error on POST request", new SocketTimeoutException("Read timed out"));
        var streaming = new WebClientRequestException(new HttpTimeoutException("request timed out"), HttpMethod.POST, URL, HttpHeaders.EMPTY);
        var operatorTimeout = new TimeoutException("Did not observe any item or terminal signal within 30000ms");
        var nettyStyle = new WebClientRequestException(new ReadTimeoutException(), HttpMethod.POST, URL, HttpHeaders.EMPTY);

        assertThat(java.util.List.<Throwable>of(jdkClient, socket, streaming, operatorTimeout, nettyStyle))
                .allSatisfy(thrown -> assertThat(UpstreamFailures.classify(thrown))
                        .extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode, UpstreamFailure::retryable)
                        .containsExactly(504, "provider_timeout", true));
    }

    /** Stands in for an HTTP client's own timeout type, which this module does not depend on. */
    private static final class ReadTimeoutException extends RuntimeException {
    }

    @Test
    void aConnectionThatWasNotMadeInTimeIsUnreachableNotATimeoutOfTheAnswer() {
        var blocking = new ResourceAccessException("I/O error on POST request", new HttpConnectTimeoutException("HTTP connect timed out"));
        var streaming = new WebClientRequestException(new HttpConnectTimeoutException("HTTP connect timed out"), HttpMethod.POST, URL, HttpHeaders.EMPTY);
        var nettyStyle = new WebClientRequestException(new ConnectTimeoutException(), HttpMethod.POST, URL, HttpHeaders.EMPTY);

        assertThat(java.util.List.<Throwable>of(blocking, streaming, nettyStyle))
                .allSatisfy(thrown -> {
                    UpstreamFailure failure = UpstreamFailures.classify(thrown);
                    assertThat(failure)
                            .extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode, UpstreamFailure::retryable)
                            .containsExactly(502, "provider_unreachable", true);
                    assertThat(failure.message()).contains("connect");
                });
    }

    /** Stands in for another HTTP client's connect timeout type. */
    private static final class ConnectTimeoutException extends RuntimeException {
    }

    @Test
    void aBodyThatCannotBeReadIsAnInvalidResponse() {
        var unreadable = new RestClientException("Error while extracting response for type [Wire]",
                new HttpMessageNotReadableException("JSON parse error", emptyMessage()));
        Throwable malformedJson = catchThrowable(() -> JsonMapper.builder().build().readTree("{\"id\": "));

        assertThat(java.util.List.of(unreadable, malformedJson, new NullPointerException("wire.choices() is null")))
                .allSatisfy(thrown -> assertThat(UpstreamFailures.classify(thrown))
                        .extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode, UpstreamFailure::retryable)
                        .containsExactly(502, "provider_invalid_response", true));
    }

    @Test
    void aBodyCutOffWhileBeingReadIsAConnectionLost() {
        var cutOff = new RestClientException("Error while extracting response for type [Wire]",
                new HttpMessageNotReadableException("I/O error while reading input message", new IOException("closed"),
                        emptyMessage()));

        assertThat(UpstreamFailures.classify(cutOff))
                .extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode, UpstreamFailure::retryable)
                .containsExactly(502, "provider_connection_lost", true);
    }

    @Test
    void anEmptyBodyIsAnInvalidResponse() {
        Throwable thrown = catchThrowable(() -> UpstreamFailures.requireBody(null));

        assertThat(UpstreamFailures.classify(thrown))
                .extracting(UpstreamFailure::httpStatus, UpstreamFailure::errorCode, UpstreamFailure::retryable)
                .containsExactly(502, "provider_invalid_response", true);
        assertThat(UpstreamFailures.classify(thrown).message()).contains("empty");
        assertThat(UpstreamFailures.requireBody("a body")).isEqualTo("a body");
    }

    @Test
    void aFailureAnAdapterAlreadyClassifiedIsLeftExactlyAsItIs() {
        var typed = new ProviderStreamException(424, "provider_error", "modelStreamErrorException: bad stream", false);

        assertThat(UpstreamFailures.classify(typed)).isEqualTo(UpstreamFailure.from(typed));
        assertThat(StreamFailures.translate(typed)).isSameAs(typed);
    }

    @Test
    void everyStreamFailureBecomesATypedProviderStreamException() {
        assertThat(StreamFailures.translate(new NullPointerException("boom")))
                .isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
                    assertThat(failure.httpStatus()).isEqualTo(502);
                    assertThat(failure.errorCode()).isEqualTo("provider_invalid_response");
                    assertThat(failure.retryable()).isTrue();
                });
    }
}
