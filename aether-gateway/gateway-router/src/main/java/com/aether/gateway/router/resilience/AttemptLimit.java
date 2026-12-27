package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.TimeoutBudget;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;

import java.time.Duration;

/**
 * Issue #193: how long one attempt may take, and which limit that is.
 * An attempt has its own limit ({@code response}, or {@code firstChunk}
 * for a stream) but never more than what is left of the request's time,
 * so the limit that binds is the shorter of the two; {@code name} says
 * which, for the error the client and the operator read.
 */
record AttemptLimit(Duration duration, UpstreamLimit name, Duration requestTotal) {

    static final String ERROR_CODE = "provider_timeout";
    private static final int GATEWAY_TIMEOUT = 504;

    static AttemptLimit of(UpstreamLimit ownLimit, Duration ownValue, TimeoutBudget budget, Duration requestTotal) {
        return budget.remaining().compareTo(ownValue) < 0
                ? new AttemptLimit(budget.remaining(), UpstreamLimit.REQUEST, requestTotal)
                : new AttemptLimit(ownValue, ownLimit, requestTotal);
    }

    static AttemptLimit betweenChunks(Duration streamIdle) {
        return new AttemptLimit(streamIdle, UpstreamLimit.STREAM_IDLE, streamIdle);
    }


    ProviderResponse.ProviderError timedOut(String provider) {
        return new ProviderResponse.ProviderError(ERROR_CODE, describe(provider), GATEWAY_TIMEOUT, true);
    }

    ProviderStreamException streamTimedOut(String provider) {
        return new ProviderStreamException(GATEWAY_TIMEOUT, ERROR_CODE, describe(provider), true);
    }

    private String describe(String provider) {
        return switch (name) {
            case REQUEST -> "Provider " + provider + " did not answer in the " + text(duration) + " left of the "
                    + text(requestTotal) + " the request has (timeouts.request)";
            case FIRST_CHUNK -> "Provider " + provider + " did not start its stream within " + text(duration) + " (timeouts.firstChunk)";
            case STREAM_IDLE -> "Provider " + provider + " sent nothing for " + text(duration)
                    + " in the middle of its stream (timeouts.streamIdle)";
            default -> "Provider " + provider + " did not answer within " + text(duration) + " (timeouts." + name.key() + ")";
        };
    }

    /** A duration as routing.yaml writes one: {@code 400ms}, {@code 30s}, {@code 1m30s}, {@code 1h}. */
    static String text(Duration duration) {
        if (duration.isZero()) {
            return "0s";
        }
        StringBuilder text = new StringBuilder();
        append(text, duration.toHours(), "h");
        append(text, duration.toMinutesPart(), "m");
        append(text, duration.toSecondsPart(), "s");
        append(text, duration.toMillisPart(), "ms");
        return text.isEmpty() ? duration.toString() : text.toString();
    }

    private static void append(StringBuilder text, long amount, String unit) {
        if (amount > 0) {
            text.append(amount).append(unit);
        }
    }
}
