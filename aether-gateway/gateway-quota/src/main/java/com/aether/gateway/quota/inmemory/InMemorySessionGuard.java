package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.domain.RunLimits;
import com.aether.gateway.core.domain.SessionAdmission;
import com.aether.gateway.core.domain.SessionId;
import com.aether.gateway.core.domain.SessionLimits;
import com.aether.gateway.core.domain.SessionTotals;
import com.aether.gateway.core.port.SessionGuardPort;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

public class InMemorySessionGuard implements SessionGuardPort {

    public static final Duration IDLE_TTL = Duration.ofHours(24);
    static final Duration SWEEP_INTERVAL = Duration.ofMinutes(1);

    private record Tracked(SessionTotals totals, Instant expiresAt, RunLimits run) {
    }

    private final InstantSource clock;
    private final Map<String, Tracked> sessions = new ConcurrentHashMap<>();
    private final AtomicReference<Instant> nextSweep = new AtomicReference<>(Instant.MIN);

    public InMemorySessionGuard(InstantSource clock) {
        this.clock = clock;
    }

    @Override
    public SessionAdmission admit(String keyId, SessionId sessionId, SessionLimits limits) {
        Instant now = clock.instant();
        sweepIfDue(now);
        AtomicReference<SessionAdmission> admission = new AtomicReference<>();
        sessions.compute(keyOf(keyId, sessionId), (ignored, current) -> {
            SessionTotals totals = liveTotals(current, now);
            SessionAdmission decided = limits.breach(totals)
                    .<SessionAdmission>map(reason -> new SessionAdmission.Rejected(reason, totals))
                    .orElseGet(() -> new SessionAdmission.Admitted(totals.plusTurn()));
            admission.set(decided);
            SessionTotals kept = decided instanceof SessionAdmission.Admitted admitted ? admitted.totals() : totals;
            return new Tracked(kept, now.plus(IDLE_TTL), liveRun(current, now));
        });
        return admission.get();
    }

    @Override
    public Optional<SessionTotals> recordUsage(String keyId, SessionId sessionId, long tokens, BigDecimal costUsd) {
        Instant now = clock.instant();
        return Optional.of(sessions.compute(keyOf(keyId, sessionId), (ignored, current) ->
                        new Tracked(liveTotals(current, now).plusUsage(tokens, costUsd), now.plus(IDLE_TTL), liveRun(current, now)))
                .totals());
    }

    @Override
    public void releaseTurn(String keyId, SessionId sessionId) {
        Instant now = clock.instant();
        sessions.computeIfPresent(keyOf(keyId, sessionId), (ignored, current) ->
                new Tracked(liveTotals(current, now).minusTurn(), current.expiresAt(), liveRun(current, now)));
    }

    @Override
    public RunLimits fixRunLimits(String keyId, SessionId sessionId, RunLimits requested) {
        Instant now = clock.instant();
        return sessions.compute(keyOf(keyId, sessionId), (ignored, current) ->
                        new Tracked(liveTotals(current, now), now.plus(IDLE_TTL), liveRun(current, now).tightenedBy(requested)))
                .run();
    }

    int trackedSessionCount() {
        return sessions.size();
    }

    private void sweepIfDue(Instant now) {
        Instant due = nextSweep.get();
        if (now.isBefore(due) || !nextSweep.compareAndSet(due, now.plus(SWEEP_INTERVAL))) {
            return;
        }
        sessions.values().removeIf(tracked -> !tracked.expiresAt().isAfter(now));
    }

    private static SessionTotals liveTotals(Tracked current, Instant now) {
        return current == null || !current.expiresAt().isAfter(now) ? SessionTotals.EMPTY : current.totals();
    }

    private static RunLimits liveRun(Tracked current, Instant now) {
        return current == null || !current.expiresAt().isAfter(now) ? RunLimits.NONE : current.run();
    }

    private static String keyOf(String keyId, SessionId sessionId) {
        return keyId + ":" + sessionId.value();
    }
}
