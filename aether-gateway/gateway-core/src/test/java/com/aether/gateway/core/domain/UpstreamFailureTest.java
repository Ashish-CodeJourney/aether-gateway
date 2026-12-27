package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class UpstreamFailureTest {

    @ParameterizedTest
    @CsvSource({"408,true", "429,true", "500,true", "502,true", "503,true", "504,true", "529,true",
            "400,false", "401,false", "404,false", "422,false"})
    void anHttpStatusFromTheProviderKeepsItsStatusAndIsRetryableByTheSharedRule(int status, boolean retryable) {
        UpstreamFailure failure = UpstreamFailure.httpStatus(status, "upstream said " + status);

        assertThat(failure).isEqualTo(new UpstreamFailure(status, "provider_error", "upstream said " + status, retryable));
    }

    @Test
    void aProviderThatCannotBeReachedIsARetryableBadGateway() {
        assertThat(UpstreamFailure.unreachable("Connection refused"))
                .isEqualTo(new UpstreamFailure(502, "provider_unreachable", "Connection refused", true));
    }

    @Test
    void aProviderThatDoesNotAnswerInTimeIsARetryableGatewayTimeout() {
        assertThat(UpstreamFailure.timedOut("request timed out"))
                .isEqualTo(new UpstreamFailure(504, "provider_timeout", "request timed out", true));
    }

    @Test
    void anEmptyOrUnreadableAnswerIsARetryableBadGateway() {
        assertThat(UpstreamFailure.invalidResponse("empty body"))
                .isEqualTo(new UpstreamFailure(502, "provider_invalid_response", "empty body", true));
    }

    @Test
    void aConnectionLostWhileTheAnswerWasBeingReadIsARetryableBadGateway() {
        assertThat(UpstreamFailure.connectionLost("closed early"))
                .isEqualTo(new UpstreamFailure(502, "provider_connection_lost", "closed early", true));
    }

    @Test
    void aProviderSpecificCodeIsRetryableByItsStatus() {
        assertThat(UpstreamFailure.of(502, "provider_auth_unavailable", "metadata endpoint down").retryable()).isTrue();
        assertThat(UpstreamFailure.of(401, "provider_credentials_missing", "no credentials").retryable()).isFalse();
    }

    @Test
    void theSameFailureIsReportedTheSameWayOnChatStreamingAndEmbeddings() {
        UpstreamFailure failure = UpstreamFailure.httpStatus(500, "boom");

        ProviderResponse.ProviderError error = failure.asProviderError();
        ProviderStreamException streamFailure = failure.asStreamException();
        EmbeddingOutcome.Failure embeddingFailure = failure.asEmbeddingFailure();

        assertThat(error).isEqualTo(new ProviderResponse.ProviderError("provider_error", "boom", 500, true));
        assertThat(embeddingFailure.error()).isEqualTo(error);
        assertThat(streamFailure.httpStatus()).isEqualTo(500);
        assertThat(streamFailure.errorCode()).isEqualTo("provider_error");
        assertThat(streamFailure.getMessage()).isEqualTo("boom");
        assertThat(streamFailure.retryable()).isTrue();
    }

    @Test
    void aStreamFailureAlreadyClassifiedKeepsEverythingItCarried() {
        var typed = new ProviderStreamException(424, "provider_error", "modelStreamErrorException: bad stream", false);

        assertThat(UpstreamFailure.from(typed))
                .isEqualTo(new UpstreamFailure(424, "provider_error", "modelStreamErrorException: bad stream", false));
    }

    @Test
    void missingCredentialsKeepTheDocumentedStatusAndCodeAndAreNotRetriedOnTheSameProvider() {
        UpstreamFailure failure = UpstreamFailure.credentialsMissing("environment variable OPENAI_API_KEY is not set");

        assertThat(failure.httpStatus()).isEqualTo(401);
        assertThat(failure.errorCode()).isEqualTo("provider_credentials_missing");
        assertThat(failure.retryable()).isFalse();
        assertThat(failure.message()).isEqualTo("environment variable OPENAI_API_KEY is not set");
    }
}
