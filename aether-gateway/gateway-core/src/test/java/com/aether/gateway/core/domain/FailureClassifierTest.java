package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class FailureClassifierTest {

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 500, 502, 503, 504, 529})
    void theStatusesAProviderUsesForTryAgainOrTryElsewhereAreRetryable(int status) {
        assertThat(FailureClassifier.isRetryable(status)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = {501, 507, 520, 522, 524, 599})
    void anyOtherServerErrorIsRetryableBecauseAnotherProviderMayAnswer(int status) {
        assertThat(FailureClassifier.isRetryable(status)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404, 409, 413, 422, 499})
    void aClientErrorIsTerminalBecauseEveryProviderWouldGetTheSameBadRequest(int status) {
        assertThat(FailureClassifier.isRetryable(status)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 204, 302, 600})
    void aStatusThatIsNotAnErrorIsNotRetryable(int status) {
        assertThat(FailureClassifier.isRetryable(status)).isFalse();
    }

    @Test
    void aProviderErrorFailsOverOnARetryableStatusWhateverTheAdapterFlagged() {
        var unflagged = new ProviderResponse.ProviderError("provider_error", "boom", 500, false);

        assertThat(FailureClassifier.failsOver(unflagged)).isTrue();
    }

    @Test
    void aProviderErrorFailsOverWhenTheAdapterKnowsItIsTransientDespiteItsStatus() {
        var flagged = new ProviderResponse.ProviderError("model_loading", "warming up", 409, true);

        assertThat(FailureClassifier.failsOver(flagged)).isTrue();
    }

    @Test
    void aProviderErrorThatIsNeitherFlaggedNorARetryableStatusIsTerminal() {
        var terminal = new ProviderResponse.ProviderError("provider_error", "bad request", 400, false);

        assertThat(FailureClassifier.failsOver(terminal)).isFalse();
    }

    @Test
    void aStreamFailureFollowsTheSameRuleAsAProviderError() {
        assertThat(FailureClassifier.failsOver(new ProviderStreamException(502, "provider_error", "bad gateway", false))).isTrue();
        assertThat(FailureClassifier.failsOver(new ProviderStreamException(409, "model_loading", "warming up", true))).isTrue();
        assertThat(FailureClassifier.failsOver(new ProviderStreamException(404, "provider_error", "no such model", false))).isFalse();
    }

    /**
     * A provider that did not answer in time has already cost the request
     * a whole limit. Asking it again would cost another, so the request
     * goes straight to the next provider.
     */
    @Test
    void aTimeoutFailsOverButIsNotTriedAgainOnTheSameProvider() {
        var timedOut = new ProviderResponse.ProviderError("provider_timeout", "no answer", 504, true);
        var timedOutStream = new ProviderStreamException(504, "provider_timeout", "no first chunk", true);

        assertThat(FailureClassifier.failsOver(timedOut)).isTrue();
        assertThat(FailureClassifier.retriesOnTheSameProvider(timedOut)).isFalse();
        assertThat(FailureClassifier.failsOver(timedOutStream)).isTrue();
        assertThat(FailureClassifier.retriesOnTheSameProvider(timedOutStream)).isFalse();
    }

    @Test
    void everyOtherFailureThatFailsOverIsTriedAgainOnTheSameProviderFirst() {
        assertThat(FailureClassifier.retriesOnTheSameProvider(new ProviderResponse.ProviderError("provider_error", "boom", 503, false))).isTrue();
        assertThat(FailureClassifier.retriesOnTheSameProvider(new ProviderResponse.ProviderError("provider_unreachable", "refused", 502, true))).isTrue();
        assertThat(FailureClassifier.retriesOnTheSameProvider(new ProviderResponse.ProviderError("provider_error", "a gateway in between gave up", 504, false))).isTrue();
        assertThat(FailureClassifier.retriesOnTheSameProvider(new ProviderStreamException(429, "rate_limited", "slow down", false))).isTrue();
    }

    @Test
    void aFailureThatDoesNotFailOverIsNotTriedAgainEither() {
        assertThat(FailureClassifier.retriesOnTheSameProvider(new ProviderResponse.ProviderError("provider_error", "bad request", 400, false))).isFalse();
        assertThat(FailureClassifier.retriesOnTheSameProvider(new ProviderStreamException(404, "provider_error", "no such model", false))).isFalse();
    }

    @Test
    void missingCredentialsAreRecognisedByTheirCodeOnBothKindsOfFailure() {
        ProviderResponse.ProviderError error = UpstreamFailure.credentialsMissing("no key").asProviderError();
        ProviderStreamException streamFailure = UpstreamFailure.credentialsMissing("no key").asStreamException();

        assertThat(FailureClassifier.isMissingCredentials(error)).isTrue();
        assertThat(FailureClassifier.isMissingCredentials(streamFailure)).isTrue();
    }

    @Test
    void anUpstream401IsNotMissingCredentials() {
        var upstream401 = new ProviderResponse.ProviderError("provider_error", "401 Unauthorized", 401, false);

        assertThat(FailureClassifier.isMissingCredentials(upstream401)).isFalse();
        assertThat(FailureClassifier.isMissingCredentials(new ProviderStreamException(401, "provider_error", "401", false))).isFalse();
    }
}
