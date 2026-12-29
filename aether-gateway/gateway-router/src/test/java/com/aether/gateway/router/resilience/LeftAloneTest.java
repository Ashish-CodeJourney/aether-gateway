package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** Two requests that hear from one provider at nearly the same time. */
class LeftAloneTest {

    private static final ChainMember MEMBER = new ChainMember("busy", "m", null);

    /** The first request has read the clock and is held up; a second one records what it was told before the first goes on. */
    @Test
    void aRequestThatWasHeldUpDoesNotReplaceWhatTheProviderSaidSince() {
        AtomicReference<Runnable> meanwhile = new AtomicReference<>(() -> { });
        long[] now = {0};
        LeftAlone leftAlone = new LeftAlone(() -> {
            long read = now[0];
            meanwhile.getAndSet(() -> { }).run();
            return read;
        }, Duration.ofHours(1));
        LeftAlone.ForOneRequest request = leftAlone.forRequest(java.util.List.of(MEMBER), null, null);
        meanwhile.set(() -> {
            now[0] = Duration.ofMillis(1).toNanos();
            request.askedToWait(MEMBER, Optional.of(Duration.ofSeconds(1)));
        });

        request.askedToWait(MEMBER, Optional.of(Duration.ofHours(20)));

        assertThat(request.timeLeft(MEMBER)).contains(Duration.ofSeconds(1));
    }

    @Test
    void ofTwoAnswersAtTheSameInstantTheOneRecordedLastCounts() {
        LeftAlone.ForOneRequest request = new LeftAlone(() -> 0, Duration.ofHours(1)).forRequest(java.util.List.of(MEMBER), null, null);

        request.askedToWait(MEMBER, Optional.of(Duration.ofSeconds(9)));
        request.askedToWait(MEMBER, Optional.of(Duration.ofSeconds(1)));

        assertThat(request.timeLeft(MEMBER)).contains(Duration.ofSeconds(1));
    }
}
