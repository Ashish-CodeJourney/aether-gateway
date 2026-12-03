package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.domain.SessionAdmission;
import com.aether.gateway.core.domain.SessionId;
import com.aether.gateway.core.domain.SessionLimits;
import com.aether.gateway.core.port.SessionGuardPort;
import com.aether.gateway.quota.SessionGuardContract;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class InMemorySessionGuardTest extends SessionGuardContract {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-30T12:00:00Z"));
    private final InMemorySessionGuard guard = new InMemorySessionGuard(clock);

    @Override
    protected SessionGuardPort guard() {
        return guard;
    }

    @Test
    void aSessionIdleForLongerThanItsTtlStartsAfresh() {
        var sessionId = new SessionId("idle");
        var cap = new SessionLimits(null, 1L, null, null);
        guard.admit("k", sessionId, cap);

        clock.advance(InMemorySessionGuard.IDLE_TTL.plusSeconds(1));

        assertThat(guard.admit("k", sessionId, cap)).isInstanceOf(SessionAdmission.Admitted.class);
    }

    @Test
    void aSessionActiveWithinItsTtlKeepsItsTotals() {
        var sessionId = new SessionId("active");
        var cap = new SessionLimits(null, 1L, null, null);
        guard.admit("k", sessionId, cap);

        clock.advance(InMemorySessionGuard.IDLE_TTL.minus(Duration.ofSeconds(1)));

        assertThat(guard.admit("k", sessionId, cap)).isInstanceOf(SessionAdmission.Rejected.class);
    }

    @Test
    void aSessionIdleForExactlyItsTtlHasExpired() {
        var sessionId = new SessionId("boundary");
        var cap = new SessionLimits(null, 1L, null, null);
        guard.admit("k", sessionId, cap);

        clock.advance(InMemorySessionGuard.IDLE_TTL);

        assertThat(guard.admit("k", sessionId, cap)).isInstanceOf(SessionAdmission.Admitted.class);
    }

    @Test
    void idleSessionsAreDroppedFromMemoryEvenIfTheyAreNeverTouchedAgain() {
        guard.admit("k", new SessionId("abandoned-1"), SessionLimits.NONE);
        guard.admit("k", new SessionId("abandoned-2"), SessionLimits.NONE);

        clock.advance(InMemorySessionGuard.IDLE_TTL.plusSeconds(1));
        guard.admit("k", new SessionId("fresh"), SessionLimits.NONE);

        assertThat(guard.trackedSessionCount()).isEqualTo(1);
    }

    @Test
    void sessionsStillWithinTheirTtlAreKeptWhenOthersAreSwept() {
        guard.admit("k", new SessionId("old"), SessionLimits.NONE);
        clock.advance(InMemorySessionGuard.IDLE_TTL.minus(Duration.ofMinutes(10)));
        guard.admit("k", new SessionId("recent"), SessionLimits.NONE);

        clock.advance(Duration.ofMinutes(20));
        guard.admit("k", new SessionId("fresh"), SessionLimits.NONE);

        assertThat(guard.trackedSessionCount()).isEqualTo(2);
    }
}
