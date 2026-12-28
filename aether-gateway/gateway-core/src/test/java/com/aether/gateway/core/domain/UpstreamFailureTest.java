package com.aether.gateway.core.domain;

import java.util.List;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class UpstreamFailureTest {

    @ParameterizedTest
    @CsvSource({"408,true", "429,true", "500,true", "502,true", "503,true", "504,true", "529,true",
            "400,false", "404,false", "422,false", "499,false"})
    void anHttpStatusFromTheProviderKeepsItsStatusAndIsRetryableByTheSharedRule(int status, boolean retryable) {
        UpstreamFailure failure = UpstreamFailure.httpStatus(status, "upstream said " + status);

        assertThat(failure).isEqualTo(new UpstreamFailure(status, "provider_error", "upstream said " + status, retryable));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void refusedCredentialsMoveOnToAnotherProviderUnderACodeOfTheirOwnAndWithoutTheProvidersWords(int status) {
        UpstreamFailure failure = UpstreamFailure.httpStatus(status, "Incorrect API key provided: sk-abc123");

        assertThat(failure.httpStatus()).isEqualTo(status);
        assertThat(failure.errorCode()).isEqualTo("provider_auth_failed");
        assertThat(failure.message()).contains(String.valueOf(status)).doesNotContain("sk-abc123");
        assertThat(FailureClassifier.failsOver(failure.asProviderError())).isTrue();
        assertThat(FailureClassifier.retriesOnTheSameProvider(failure.asProviderError())).isFalse();
        assertThat(FailureClassifier.failsOver(failure.asStreamException())).isTrue();
        assertThat(FailureClassifier.retriesOnTheSameProvider(failure.asStreamException())).isFalse();
    }

    @Test
    void refusedCredentialsThatBelongToTheCallerEndTheRequest() {
        UpstreamFailure failure = UpstreamFailure.httpStatus(401, "no").ofTheCallersKey();

        assertThat(failure.errorCode()).isEqualTo("provider_auth_failed");
        assertThat(FailureClassifier.failsOver(failure.asProviderError())).isFalse();
    }

    @Test
    void onlyARefusedKeyIsBlamedOnTheCallersKey() {
        UpstreamFailure busy = UpstreamFailure.httpStatus(429, "busy");

        assertThat(busy.ofTheCallersKey()).isEqualTo(busy);
    }

    @Test
    void contentTheProviderFilteredEndsTheRequestAndNamesTheCategory() {
        UpstreamFailure failure = UpstreamFailure.contentFiltered(Optional.of("violence"));

        assertThat(failure.httpStatus()).isEqualTo(400);
        assertThat(failure.errorCode()).isEqualTo("content_filtered");
        assertThat(failure.message()).contains("violence");
        assertThat(FailureClassifier.failsOver(failure.asProviderError())).isFalse();
    }

    @Test
    void contentFilteredWithoutACategorySaysSoPlainly() {
        assertThat(UpstreamFailure.contentFiltered(Optional.empty()).message()).isEqualTo("The provider's content filter blocked this request or its answer");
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

    @Test
    void aRefusedKeyNeverCarriesAWaitBecauseWaitingDoesNotMakeItValid() {
        Optional<Duration> hint = Optional.of(Duration.ofSeconds(5));

        assertThat(UpstreamFailure.credentialsRefused(403).withRetryAfter(hint).retryAfter()).isEmpty();
        assertThat(new ProviderResponse.ProviderError("provider_auth_failed", "m", 403, true).withRetryAfter(hint).retryAfter()).isEmpty();
        assertThat(new ProviderStreamException(403, "provider_auth_failed", "m", true, hint).retryAfter()).isEmpty();
        assertThat(UpstreamFailure.httpStatus(429, "m").withRetryAfter(hint).retryAfter()).isEqualTo(hint);
    }

    @Test
    void theUsageOfABlockedAnswerAndTheProvidersNameForTheErrorSurviveEveryForm() {
        UpstreamFailure failure = UpstreamFailure.credentialsRefused(401)
                .withUsage(Optional.of(Usage.of(3, 4))).withProviderCode(Optional.of("invalid_api_key"));

        assertThat(UpstreamFailure.from(failure.asProviderError())).isEqualTo(failure);
        assertThat(UpstreamFailure.from(failure.asStreamException())).isEqualTo(failure);
        assertThat(failure.ofTheCallersKey().providerCode()).contains("invalid_api_key");
        assertThat(failure.ofTheCallersKey().usage()).contains(Usage.of(3, 4));
        assertThat(failure.asProviderError().withRetryAfter(Optional.empty()).usage()).contains(Usage.of(3, 4));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "two words", "sk/1", "line\nbreak", "a:b", "k\u00e9y",
            "a2345678901234567890123456789012345678901234567890123456789012345"})
    void aProvidersNameForAnErrorIsKeptOnlyWhenItCanBeNothingButAName(String text) {
        assertThat(UpstreamFailure.credentialsRefused(401).withProviderCode(Optional.of(text)).providerCode()).isEmpty();
        assertThat(UpstreamFailure.credentialsRefused(401).withProviderCode(Optional.of("Invalid_Key-2.x")).providerCode()).contains("Invalid_Key-2.x");
    }

    @Test
    void anErrorMadeWithoutUsageOrTheProvidersNameForItHasNeither() {
        Optional<EndedBy> primary = Optional.of(new EndedBy("primary", "m"));

        ProviderResponse.ProviderError error = new ProviderResponse.ProviderError(
                "provider_error", "busy", 429, true, 1, List.of("primary"), 1, Optional.of(Duration.ofSeconds(3)), primary);

        assertThat(error.retryAfter()).contains(Duration.ofSeconds(3));
        assertThat(error.endedBy()).isEqualTo(primary);
        assertThat(error.usage()).isEmpty();
        assertThat(error.providerCode()).isEmpty();
    }
}
