package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.ProviderAttempt;

import java.time.Duration;

/**
 * Watches one routed call: told about every attempt at a provider as it
 * starts and as it ends, retries and failovers included. Pass one to
 * {@link ChatCompletionUseCase#complete(com.aether.gateway.core.domain.ChatCompletionRequest, ProviderAttemptObserver)}
 * or its streaming counterpart to log, count or trace attempts. It is not
 * needed to learn who answered: the answer says so itself.
 *
 * <p>A provider that is passed over, for an open circuit or a full
 * bulkhead say, is reported too, on a streamed call as on any other. To
 * count only the calls that reached a provider, as
 * {@code upstreamAttempts} does, ask
 * {@link AttemptOutcome#reachedAProvider()}.
 *
 * <p><b>Threads.</b> For a call that is not streamed, both methods run on
 * the thread that made the call. For a stream they run on whichever
 * thread carries the stream's signals at that moment, so an observer
 * passed to a stream must not rely on thread-locals and must publish what
 * it collects safely. The attempts of one call are reported one after
 * another, never at the same time. In one case the end of an attempt is
 * reported after the start of the next: on a strict request whose only
 * providers left are yet to be built, it is not known before one of them
 * is called whether the request moved on or was over. The end then comes
 * with the time that has passed since, see
 * {@link InFlightAttempt#endedEarlier}. The router waits for each method to
 * return, so an observer must not block.
 *
 * <p><b>Failures.</b> An observer that throws a {@link RuntimeException},
 * or returns null, does not fail the call: the router logs it and carries
 * on.
 */
public interface ProviderAttemptObserver {

    ProviderAttemptObserver NOOP = attempt -> outcome -> {
    };

    /** An attempt is about to be made; the result is told how it ended. */
    InFlightAttempt started(ProviderAttempt attempt);

    interface InFlightAttempt {
        /** Called once, when the attempt is over. For a stream that was served, that is when the stream ends. */
        void ended(AttemptOutcome outcome);

        /**
         * Called in place of {@link #ended} when the attempt was over
         * {@code ago} before now, because how it ended could not be told
         * at once. An observer that measures attempts takes {@code ago}
         * off its own time; for any other it is the same as
         * {@code ended}.
         */
        default void endedEarlier(AttemptOutcome outcome, Duration ago) {
            ended(outcome);
        }
    }
}
