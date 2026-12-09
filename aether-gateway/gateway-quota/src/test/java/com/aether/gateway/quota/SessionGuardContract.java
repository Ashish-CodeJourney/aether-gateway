package com.aether.gateway.quota;

import com.aether.gateway.core.domain.RunLimits;
import com.aether.gateway.core.domain.SessionAdmission;
import com.aether.gateway.core.domain.SessionId;
import com.aether.gateway.core.domain.SessionLimits;
import com.aether.gateway.core.domain.SessionRejection;
import com.aether.gateway.core.domain.SessionTotals;
import com.aether.gateway.core.port.SessionGuardPort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class SessionGuardContract {

    protected abstract SessionGuardPort guard();

    private static String freshKeyId() {
        return "session-contract-" + UUID.randomUUID();
    }

    private static SessionId session() {
        return new SessionId("s-" + UUID.randomUUID());
    }

    private static SessionLimits turnCap(long turns) {
        return new SessionLimits(null, turns, null, null);
    }

    @Test
    void theFirstTurnOfAnUncappedSessionIsAdmittedAndCounted() {
        SessionAdmission admission = guard().admit(freshKeyId(), session(), SessionLimits.NONE);

        assertThat(admission).isInstanceOfSatisfying(SessionAdmission.Admitted.class,
                admitted -> assertThat(admitted.totals().turns()).isEqualTo(1));
    }

    @Test
    void turnsAreAdmittedUpToTheCapAndTheNextIsRejected() {
        String keyId = freshKeyId();
        SessionId sessionId = session();
        guard().admit(keyId, sessionId, turnCap(2));
        guard().admit(keyId, sessionId, turnCap(2));

        SessionAdmission third = guard().admit(keyId, sessionId, turnCap(2));

        assertThat(third).isInstanceOfSatisfying(SessionAdmission.Rejected.class, rejected -> {
            assertThat(rejected.reason()).isEqualTo(SessionRejection.TURN_LIMIT);
            assertThat(rejected.totals().turns()).isEqualTo(2);
        });
    }

    @Test
    void aRejectedTurnIsNotCounted() {
        String keyId = freshKeyId();
        SessionId sessionId = session();
        guard().admit(keyId, sessionId, turnCap(1));
        guard().admit(keyId, sessionId, turnCap(1));

        SessionAdmission raised = guard().admit(keyId, sessionId, turnCap(2));

        assertThat(raised).isInstanceOfSatisfying(SessionAdmission.Admitted.class,
                admitted -> assertThat(admitted.totals().turns()).isEqualTo(2));
    }

    @Test
    void aReleasedTurnNoLongerCountsTowardsTheCap() {
        String keyId = freshKeyId();
        SessionId sessionId = session();
        guard().admit(keyId, sessionId, turnCap(1));

        guard().releaseTurn(keyId, sessionId);

        assertThat(guard().admit(keyId, sessionId, turnCap(1))).isInstanceOfSatisfying(SessionAdmission.Admitted.class,
                admitted -> assertThat(admitted.totals().turns()).isEqualTo(1));
    }

    @Test
    void releasingATurnOfASessionWithNoTurnsLeavesItAtZero() {
        String keyId = freshKeyId();
        SessionId sessionId = session();

        guard().releaseTurn(keyId, sessionId);

        assertThat(guard().admit(keyId, sessionId, SessionLimits.NONE)).isInstanceOfSatisfying(SessionAdmission.Admitted.class,
                admitted -> assertThat(admitted.totals().turns()).isEqualTo(1));
    }

    @Test
    void recordedUsageAccumulatesIntoTheRunningTotals() {
        String keyId = freshKeyId();
        SessionId sessionId = session();
        guard().admit(keyId, sessionId, SessionLimits.NONE);
        guard().recordUsage(keyId, sessionId, 100, new BigDecimal("0.000150"));

        SessionTotals totals = guard().recordUsage(keyId, sessionId, 50, new BigDecimal("0.000075")).orElseThrow();

        assertThat(totals.turns()).isEqualTo(1);
        assertThat(totals.tokens()).isEqualTo(150);
        assertThat(totals.costUsd()).isEqualByComparingTo("0.000225");
    }

    @Test
    void spendReachingTheCapRejectsTheNextTurnAsABudgetBreach() {
        String keyId = freshKeyId();
        SessionId sessionId = session();
        var limits = new SessionLimits(new BigDecimal("0.01"), null, null, null);
        guard().admit(keyId, sessionId, limits);
        guard().recordUsage(keyId, sessionId, 10, new BigDecimal("0.01"));

        SessionAdmission next = guard().admit(keyId, sessionId, limits);

        assertThat(next).isInstanceOfSatisfying(SessionAdmission.Rejected.class,
                rejected -> assertThat(rejected.reason()).isEqualTo(SessionRejection.BUDGET_EXCEEDED));
    }

    @Test
    void spendJustBelowTheCapStillAdmits() {
        String keyId = freshKeyId();
        SessionId sessionId = session();
        var limits = new SessionLimits(new BigDecimal("0.01"), null, null, null);
        guard().admit(keyId, sessionId, limits);
        guard().recordUsage(keyId, sessionId, 10, new BigDecimal("0.009999"));

        assertThat(guard().admit(keyId, sessionId, limits)).isInstanceOf(SessionAdmission.Admitted.class);
    }

    @Test
    void tokensReachingTheCapRejectTheNextTurnAsABudgetBreach() {
        String keyId = freshKeyId();
        SessionId sessionId = session();
        var limits = new SessionLimits(null, null, 100L, null);
        guard().admit(keyId, sessionId, limits);
        guard().recordUsage(keyId, sessionId, 100, BigDecimal.ZERO);

        SessionAdmission next = guard().admit(keyId, sessionId, limits);

        assertThat(next).isInstanceOfSatisfying(SessionAdmission.Rejected.class,
                rejected -> assertThat(rejected.reason()).isEqualTo(SessionRejection.BUDGET_EXCEEDED));
    }

    @Test
    void sessionsAreIsolatedPerKeyAndPerSessionId() {
        String keyId = freshKeyId();
        SessionId sessionId = session();
        guard().admit(keyId, sessionId, turnCap(1));

        assertThat(guard().admit(keyId, session(), turnCap(1))).isInstanceOf(SessionAdmission.Admitted.class);
        assertThat(guard().admit(freshKeyId(), sessionId, turnCap(1))).isInstanceOf(SessionAdmission.Admitted.class);
    }

    @Test
    void concurrentTurnsNeverExceedTheTurnCap() throws Exception {
        String keyId = freshKeyId();
        SessionId sessionId = session();
        int attempts = 50;
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<SessionAdmission>> calls = IntStream.range(0, attempts)
                .<Callable<SessionAdmission>>mapToObj(i -> () -> {
                    start.await();
                    return guard().admit(keyId, sessionId, turnCap(10));
                })
                .toList();
        List<Future<SessionAdmission>> futures = calls.stream().map(pool::submit).toList();
        start.countDown();

        long admitted = 0;
        for (Future<SessionAdmission> future : futures) {
            admitted += future.get() instanceof SessionAdmission.Admitted ? 1 : 0;
        }
        pool.shutdown();

        assertThat(admitted).isEqualTo(10);
    }

    @Test
    void theFirstRequestOfARunFixesItsLimits() {
        String keyId = freshKeyId();
        SessionId sessionId = session();
        RunLimits requested = new RunLimits(new BigDecimal("0.50"), 40L);

        guard().fixRunLimits(keyId, sessionId, requested);

        RunLimits fixed = guard().fixRunLimits(keyId, sessionId, RunLimits.NONE);

        assertThat(fixed.budgetUsd()).isEqualByComparingTo("0.50");
        assertThat(fixed.maxSteps()).isEqualTo(40L);
    }

    @Test
    void laterRequestsCanOnlyLowerARunsLimits() {
        String keyId = freshKeyId();
        SessionId sessionId = session();
        guard().fixRunLimits(keyId, sessionId, new RunLimits(new BigDecimal("0.50"), 40L));

        RunLimits after = guard().fixRunLimits(keyId, sessionId, new RunLimits(new BigDecimal("2.00"), 10L));

        assertThat(after.budgetUsd()).isEqualByComparingTo("0.50");
        assertThat(after.maxSteps()).isEqualTo(10L);
        assertThat(guard().fixRunLimits(keyId, sessionId, new RunLimits(null, 99L)).maxSteps()).isEqualTo(10L);
    }

    @Test
    void aSessionWithoutRunHeadersHasNoRunLimits() {
        String keyId = freshKeyId();
        SessionId sessionId = session();
        guard().admit(keyId, sessionId, SessionLimits.NONE);

        assertThat(guard().fixRunLimits(keyId, sessionId, RunLimits.NONE)).isEqualTo(RunLimits.NONE);
    }

    @Test
    void runLimitsSurviveUsageRecording() {
        String keyId = freshKeyId();
        SessionId sessionId = session();
        guard().fixRunLimits(keyId, sessionId, new RunLimits(new BigDecimal("0.25"), 3L));
        guard().admit(keyId, sessionId, SessionLimits.NONE);
        guard().recordUsage(keyId, sessionId, 10, new BigDecimal("0.01"));
        guard().releaseTurn(keyId, sessionId);

        RunLimits kept = guard().fixRunLimits(keyId, sessionId, RunLimits.NONE);

        assertThat(kept.budgetUsd()).isEqualByComparingTo("0.25");
        assertThat(kept.maxSteps()).isEqualTo(3L);
    }
}
