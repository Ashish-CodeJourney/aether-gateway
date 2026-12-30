package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;

import java.util.Objects;

/**
 * What a recording run answers with when it is to match its replay. A
 * failure keeps what only the live one says, such as how long the
 * provider asked to be left alone, and takes its text from the recording.
 */
final class AsReplayed {

    private AsReplayed() {
    }

    static ProviderResponse answer(ProviderResponse live, ProviderResponse stored) {
        return live instanceof ProviderResponse.ProviderError error && stored instanceof ProviderResponse.ProviderError masked
                ? withMessage(error, masked.message())
                : stored;
    }

    static EmbeddingOutcome outcome(EmbeddingOutcome live, EmbeddingOutcome stored) {
        return live instanceof EmbeddingOutcome.Failure failure && stored instanceof EmbeddingOutcome.Failure masked
                ? new EmbeddingOutcome.Failure(withMessage(failure.error(), masked.error().message()))
                : stored;
    }

    static Throwable failure(Throwable live, StreamEnd stored) {
        return switch (stored) {
            case StreamEnd.ProviderFailure masked when live instanceof ProviderStreamException upstream
                    && !Objects.equals(masked.message(), upstream.getMessage()) -> new ProviderStreamException(upstream.httpStatus(), upstream.errorCode(),
                            masked.message(), upstream.retryable(), upstream.retryAfter(), upstream.usage(), upstream.providerCode());
            case StreamEnd.OtherFailure masked when !Objects.equals(masked.message(), live.getMessage()) ->
                    new ReplayedStreamException(masked.exception(), masked.message());
            default -> live;
        };
    }

    private static ProviderResponse.ProviderError withMessage(ProviderResponse.ProviderError error, String message) {
        return new ProviderResponse.ProviderError(error.errorCode(), message, error.httpStatus(), error.retryable(), error.attemptCount(),
                error.failoverChain(), error.upstreamAttempts(), error.retryAfter(), error.usage(), error.providerCode(), error.endedBy());
    }
}
