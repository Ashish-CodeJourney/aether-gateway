package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ProviderAttemptObserver.InFlightAttempt;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * The end of an attempt after which only providers were left that are
 * yet to be built, on a strict request. Whether the request moved on to
 * one of them or was over is not known before the first call to them,
 * which finds out what they ignore. Until then the end is kept here, so
 * that the caller and the observer are told what they would have been
 * had it been known.
 *
 * <p>A reader that gives up on a stream does so on a thread of its own,
 * so an end is taken out before it is reported, and by one thread only.
 */
final class EndInDoubt {

    /** A provider without credentials, which ends the request with its own error when nobody comes after it. */
    record NoCredentials(ChainMember member, UpstreamFailure failure, int tries) {
    }

    private record Kept(InFlightAttempt attempt, long endedAtNanos, String errorType, Optional<Duration> retryAfter, Optional<NoCredentials> answer) {
    }

    private final AtomicReference<Kept> kept = new AtomicReference<>();
    private final LongSupplier nanoClock;

    EndInDoubt(LongSupplier nanoClock) {
        this.nanoClock = nanoClock;
    }

    void keep(InFlightAttempt attempt, String errorType, Optional<Duration> retryAfter, Optional<NoCredentials> answer) {
        theRequestMovedOn();
        kept.set(new Kept(attempt, nanoClock.getAsLong(), errorType, retryAfter, answer));
    }

    void theRequestMovedOn() {
        take().ifPresent(end -> report(end, AttemptOutcome.failedOver(end.errorType())));
    }

    /** @return what the request is answered with, when that is for the provider of this attempt to say */
    Optional<NoCredentials> theRequestWasOver() {
        Optional<Kept> last = take();
        last.ifPresent(end -> report(end, AttemptOutcome.failed(end.errorType())));
        return last.flatMap(Kept::answer);
    }

    private void report(Kept end, AttemptOutcome outcome) {
        end.attempt().endedEarlier(outcome.withRetryAfter(end.retryAfter()), Duration.ofNanos(nanoClock.getAsLong() - end.endedAtNanos()));
    }

    private Optional<Kept> take() {
        return Optional.ofNullable(kept.getAndSet(null));
    }
}
