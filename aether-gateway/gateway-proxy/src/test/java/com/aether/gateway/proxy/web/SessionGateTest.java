package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.RunLimits;
import com.aether.gateway.core.domain.SessionAdmission;
import com.aether.gateway.core.domain.SessionId;
import com.aether.gateway.core.domain.SessionLimits;
import com.aether.gateway.core.domain.SessionRejection;
import com.aether.gateway.core.domain.SessionTotals;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.SessionGuardPort;
import com.aether.gateway.quota.inmemory.InMemorySessionGuard;
import com.aether.gateway.quota.inmemory.InMemorySessionLimits;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.InstantSource;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SessionGateTest {

    private static final String KEY = "6a2f4c1e-0000-4000-8000-000000000001";
    private static final Optional<SessionId> SESSION = Optional.of(new SessionId("run-1"));

    private final InMemorySessionLimits limits = new InMemorySessionLimits();
    private final MetricsPort metrics = mock(MetricsPort.class);

    private SessionGate gateWith(SessionGuardPort guard) {
        return new SessionGate(guard, limits, new ToolArgumentsCanonicalizer(), metrics, 3);
    }

    private SessionGate gate() {
        return gateWith(new InMemorySessionGuard(InstantSource.system()));
    }

    private static List<ChatMessage> userTurn() {
        return List.of(new ChatMessage("user", "hi"));
    }

    private static List<ChatMessage> repeatedCalls(String argumentsJson, int times) {
        return IntStream.range(0, times)
                .mapToObj(i -> new ChatMessage("assistant", "", List.of(new ToolCall("c" + i, "function", "search", argumentsJson)), null))
                .toList();
    }

    @Test
    void aRequestWithoutASessionIsNotTracked() {
        var guard = mock(SessionGuardPort.class);

        SessionGate.Check check = gateWith(guard).check(KEY, Optional.empty(), userTurn());

        assertThat(check).isEqualTo(new SessionGate.Check.NoSession());
        verifyNoInteractions(guard);
    }

    @Test
    void aSessionOnAnUnkeyedRequestIsTaggedButNotGuarded() {
        var guard = mock(SessionGuardPort.class);

        SessionGate.Check check = gateWith(guard).check(null, SESSION, repeatedCalls("{}", 10));

        assertThat(check).isEqualTo(new SessionGate.Check.Untracked(SESSION.get()));
        verifyNoInteractions(guard);
    }

    @Test
    void anAdmittedTurnCarriesTheRunningTotals() {
        SessionGate.Check check = gate().check(KEY, SESSION, userTurn());

        assertThat(check).isInstanceOfSatisfying(SessionGate.Check.Tracked.class, tracked -> {
            assertThat(tracked.sessionId()).isEqualTo(SESSION.get());
            assertThat(tracked.totals().turns()).isEqualTo(1);
        });
    }

    @Test
    void theKeysConfiguredCapsAreEnforced() {
        limits.update(KEY, new SessionLimits(null, 1L, null, null));
        SessionGate gate = gate();
        gate.check(KEY, SESSION, userTurn());

        SessionGate.Check check = gate.check(KEY, SESSION, userTurn());

        assertThat(check).isEqualTo(new SessionGate.Check.Rejected(SESSION.get(), SessionRejection.TURN_LIMIT));
        verify(metrics).sessionRejected("session_turn_limit");
    }

    @Test
    void theSameToolCallRepeatedUpToTheDefaultThresholdIsALoop() {
        SessionGate.Check check = gate().check(KEY, SESSION, repeatedCalls("{\"q\":1,\"r\":2}", 3));

        assertThat(check).isEqualTo(new SessionGate.Check.Rejected(SESSION.get(), SessionRejection.TOOL_LOOP));
        verify(metrics).sessionRejected("tool_loop_detected");
    }

    @Test
    void oneRepetitionFewerIsNotALoop() {
        assertThat(gate().check(KEY, SESSION, repeatedCalls("{}", 2))).isInstanceOf(SessionGate.Check.Tracked.class);
    }

    @Test
    void aKeyCanOverrideTheLoopThreshold() {
        limits.update(KEY, new SessionLimits(null, null, null, 2));

        assertThat(gate().check(KEY, SESSION, repeatedCalls("{}", 2)))
                .isEqualTo(new SessionGate.Check.Rejected(SESSION.get(), SessionRejection.TOOL_LOOP));
    }

    @Test
    void aLoopIsRejectedBeforeTheTurnIsCounted() {
        var guard = mock(SessionGuardPort.class);

        gateWith(guard).check(KEY, SESSION, repeatedCalls("{}", 3));

        verify(guard, never()).admit(any(), any(), any());
    }

    @Test
    void anUnreachableSessionStoreFailsClosed() {
        var guard = mock(SessionGuardPort.class);
        when(guard.admit(any(), any(), any()))
                .thenReturn(new SessionAdmission.Rejected(SessionRejection.STORE_UNAVAILABLE, SessionTotals.EMPTY));

        assertThat(gateWith(guard).check(KEY, SESSION, userTurn()))
                .isEqualTo(new SessionGate.Check.Rejected(SESSION.get(), SessionRejection.STORE_UNAVAILABLE));
        verify(metrics).sessionRejected("session_store_unavailable");
    }

    @Test
    void recordingATrackedTurnReturnsTheRunningCost() {
        SessionGate gate = gate();
        var tracked = (SessionGate.Check.Tracked) gate.check(KEY, SESSION, userTurn());
        gate.record(tracked, 10, new BigDecimal("0.25"));

        Optional<SessionTotals> totals = gate.record(tracked, 5, new BigDecimal("0.50"));

        assertThat(totals).hasValueSatisfying(t -> {
            assertThat(t.costUsd()).isEqualByComparingTo("0.75");
            assertThat(t.tokens()).isEqualTo(15);
        });
    }

    @Test
    void everyCheckExceptNoSessionNamesItsSession() {
        assertThat(new SessionGate.Check.NoSession().sessionIdIfAny()).isEmpty();
        assertThat(new SessionGate.Check.Untracked(SESSION.get()).sessionIdIfAny()).isEqualTo(SESSION);
        assertThat(new SessionGate.Check.Tracked(KEY, SESSION.get(), SessionTotals.EMPTY).sessionIdIfAny()).isEqualTo(SESSION);
        assertThat(new SessionGate.Check.Rejected(SESSION.get(), SessionRejection.TOOL_LOOP).sessionIdIfAny()).isEqualTo(SESSION);
    }

    @Test
    void untrackedChecksRecordNothing() {
        assertThat(gate().record(new SessionGate.Check.NoSession(), 10, BigDecimal.ONE)).isEmpty();
    }

    @Test
    void toolCallNamesAreListedInConversationOrder() {
        var messages = List.of(
                new ChatMessage("assistant", "", List.of(
                        new ToolCall("1", "function", "search", "{}"),
                        new ToolCall("2", "function", "fetch", "{}")), null),
                new ChatMessage("tool", "result", List.of(), "1"),
                new ChatMessage("assistant", "", List.of(new ToolCall("3", "function", "search", "{}")), null));

        assertThat(SessionGate.toolCallNames(messages)).containsExactly("search", "fetch", "search");
    }

    @Test
    void aRunsStepCeilingStopsTheRunWithARunCode() {
        SessionGate gate = gate();
        RunLimits run = new RunLimits(null, 2L);
        gate.check(KEY, SESSION, userTurn(), run);
        gate.check(KEY, SESSION, userTurn(), RunLimits.NONE);

        SessionGate.Check check = gate.check(KEY, SESSION, userTurn(), RunLimits.NONE);

        assertThat(check).isEqualTo(new SessionGate.Check.Rejected(SESSION.get(), SessionRejection.RUN_STEP_LIMIT));
        verify(metrics).sessionRejected("run_step_limit");
    }

    @Test
    void aRunsBudgetStopsTheNextTurnOnceSpent() {
        SessionGate gate = gate();
        var first = gate.check(KEY, SESSION, userTurn(), new RunLimits(new BigDecimal("0.05"), null));
        gate.record(first, 10, new BigDecimal("0.05"));

        assertThat(gate.check(KEY, SESSION, userTurn(), RunLimits.NONE))
                .isEqualTo(new SessionGate.Check.Rejected(SESSION.get(), SessionRejection.RUN_BUDGET_EXCEEDED));
    }

    @Test
    void aLaterRequestCannotRaiseTheRunsLimits() {
        SessionGate gate = gate();
        gate.check(KEY, SESSION, userTurn(), new RunLimits(null, 1L));

        assertThat(gate.check(KEY, SESSION, userTurn(), new RunLimits(null, 50L)))
                .isEqualTo(new SessionGate.Check.Rejected(SESSION.get(), SessionRejection.RUN_STEP_LIMIT));
    }

    @Test
    void aRunCannotLoosenTheKeysOwnCaps() {
        limits.update(KEY, new SessionLimits(null, 1L, null, null));
        SessionGate gate = gate();
        gate.check(KEY, SESSION, userTurn(), new RunLimits(null, 10L));

        assertThat(gate.check(KEY, SESSION, userTurn(), RunLimits.NONE))
                .isEqualTo(new SessionGate.Check.Rejected(SESSION.get(), SessionRejection.TURN_LIMIT));
    }

    @Test
    void anAdmittedTurnCarriesTheRunsEffectiveLimits() {
        limits.update(KEY, new SessionLimits(new BigDecimal("0.20"), null, null, null));

        SessionGate.Check check = gate().check(KEY, SESSION, userTurn(), new RunLimits(new BigDecimal("0.50"), 5L));

        assertThat(check).isInstanceOfSatisfying(SessionGate.Check.Tracked.class, tracked -> {
            assertThat(tracked.run().budgetUsd()).isEqualByComparingTo("0.20");
            assertThat(tracked.run().maxSteps()).isEqualTo(5L);
        });
    }
}
