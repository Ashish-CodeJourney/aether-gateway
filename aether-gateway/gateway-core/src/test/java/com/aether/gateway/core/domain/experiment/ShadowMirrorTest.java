package com.aether.gateway.core.domain.experiment;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.port.ShadowRecordPort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class ShadowMirrorTest {

    private static final Instant NOW = Instant.parse("2026-12-09T15:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static final ShadowMirror.Metrics NO_METRICS = new ShadowMirror.Metrics() {
        @Override
        public void outcome(String route, String outcome) {
        }

        @Override
        public void cost(String route, BigDecimal costUsd) {
        }
    };

    private record Recording(List<ChatCompletionRequest> calls, ShadowMirror.Caller caller) {
    }

    private static Recording answering(String... answers) {
        List<ChatCompletionRequest> calls = new CopyOnWriteArrayList<>();
        List<String> queue = new ArrayList<>(List.of(answers));
        ShadowMirror.Caller caller = request -> {
            calls.add(request);
            String answer = queue.isEmpty() ? "candidate answer" : queue.removeFirst();
            return new ShadowMirror.Call("OK", null, 40, 10, 5, new BigDecimal("0.001"), answer);
        };
        return new Recording(calls, caller);
    }

    private static ShadowRecordPort storeWithSpend(BigDecimal spentToday, List<ShadowRecord> saved) {
        return new ShadowRecordPort() {
            @Override
            public void save(ShadowRecord record) {
                saved.add(record);
            }

            @Override
            public BigDecimal spentSince(String route, Instant since) {
                assertThat(since).isEqualTo(Instant.parse("2026-12-09T00:00:00Z"));
                return spentToday;
            }

            @Override
            public List<ShadowRecord> recent(String route, int limit) {
                return List.of();
            }

            @Override
            public int deleteOlderThan(Instant cutoff) {
                return 0;
            }

            @Override
            public List<ShadowStats> shadowStats() {
                return List.of();
            }
        };
    }

    private static ShadowMirror.Primary primary(String requestId) {
        ChatCompletionRequest request = new ChatCompletionRequest("chat", List.of(new ChatMessage("user", "What is 2+2?")),
                false, 0.0, List.of(), null, null, null);
        return new ShadowMirror.Primary("chat", requestId, request, "key-1", 120, "4");
    }

    private static ShadowPolicy policy(double percent, Optional<String> judge) {
        return new ShadowPolicy("chat-v2", percent, new BigDecimal("1.00"), judge);
    }

    @Test
    void aMirroredRequestCallsTheCandidateRouteAndRecordsItsOutcome() {
        List<ShadowRecord> saved = new ArrayList<>();
        Recording candidate = answering("four");
        ShadowMirror mirror = new ShadowMirror(storeWithSpend(BigDecimal.ZERO, saved), candidate.caller(), Runnable::run, CLOCK, NO_METRICS);

        mirror.mirror(policy(100, Optional.empty()), primary("r-1"));

        assertThat(candidate.calls()).singleElement().satisfies(call -> {
            assertThat(call.model()).isEqualTo("chat-v2");
            assertThat(call.messages()).extracting(ChatMessage::content).containsExactly("What is 2+2?");
        });
        assertThat(saved).singleElement().satisfies(record -> {
            assertThat(record.route()).isEqualTo("chat");
            assertThat(record.candidateRoute()).isEqualTo("chat-v2");
            assertThat(record.apiKeyId()).isEqualTo("key-1");
            assertThat(record.status()).isEqualTo("OK");
            assertThat(record.latencyMs()).isEqualTo(40);
            assertThat(record.primaryLatencyMs()).isEqualTo(120);
            assertThat(record.costUsd()).isEqualByComparingTo("0.001");
            assertThat(record.output()).isEqualTo("four");
            assertThat(record.primaryOutput()).isEqualTo("4");
            assertThat(record.judgeScore()).isNull();
            assertThat(record.createdAt()).isEqualTo(NOW);
        });
    }

    @Test
    void aStrictRequestIsMirroredWithItsParametersButNotItsStrictness() {
        Recording candidate = answering("four");
        ShadowMirror mirror = new ShadowMirror(storeWithSpend(BigDecimal.ZERO, new ArrayList<>()), candidate.caller(), Runnable::run, CLOCK, NO_METRICS);
        var options = GenerationOptions.NONE.withFrequencyPenalty(0.5);
        var strict = new ChatCompletionRequest("chat", List.of(new ChatMessage("user", "hi")), false, 0.0, List.of(), null, null, options.withStrict(true));

        mirror.mirror(policy(100, Optional.empty()), new ShadowMirror.Primary("chat", "r-1", strict, "key-1", 120, "4"));

        assertThat(candidate.calls()).singleElement().satisfies(call -> assertThat(call.options()).isEqualTo(options));
    }

    @Test
    void aboutTheConfiguredShareOfRequestsIsMirrored() {
        List<ShadowRecord> saved = new ArrayList<>();
        ShadowMirror mirror = new ShadowMirror(storeWithSpend(BigDecimal.ZERO, saved), answering().caller(), Runnable::run, CLOCK, NO_METRICS);

        IntStream.range(0, 2000).forEach(i -> mirror.mirror(policy(10, Optional.empty()), primary(UUID.randomUUID().toString())));

        assertThat(saved).hasSizeBetween(140, 260);
    }

    @Test
    void noCallIsMadeOnceTodaysShadowSpendReachesTheBudget() {
        List<ShadowRecord> saved = new ArrayList<>();
        Recording candidate = answering();
        List<String> outcomes = new ArrayList<>();
        ShadowMirror.Metrics metrics = new ShadowMirror.Metrics() {
            @Override
            public void outcome(String route, String outcome) {
                outcomes.add(route + ":" + outcome);
            }

            @Override
            public void cost(String route, BigDecimal costUsd) {
            }
        };
        ShadowMirror mirror = new ShadowMirror(storeWithSpend(new BigDecimal("1.00"), saved), candidate.caller(), Runnable::run, CLOCK, metrics);

        mirror.mirror(policy(100, Optional.empty()), primary("r-1"));

        assertThat(candidate.calls()).isEmpty();
        assertThat(saved).isEmpty();
        assertThat(outcomes).containsExactly("chat:skipped_budget");
    }

    @Test
    void aFailingCandidateIsRecordedAsAnErrorAndNeverThrows() {
        List<ShadowRecord> saved = new ArrayList<>();
        ShadowMirror.Caller failing = request -> {
            throw new IllegalStateException("upstream down");
        };
        ShadowMirror mirror = new ShadowMirror(storeWithSpend(BigDecimal.ZERO, saved), failing, Runnable::run, CLOCK, NO_METRICS);

        mirror.mirror(policy(100, Optional.empty()), primary("r-1"));

        assertThat(saved).singleElement().satisfies(record -> {
            assertThat(record.status()).isEqualTo("ERROR");
            assertThat(record.errorCode()).isEqualTo("shadow_call_failed");
            assertThat(record.output()).isNull();
            assertThat(record.costUsd()).isEqualByComparingTo("0");
        });
    }

    @Test
    void aJudgeRouteScoresTheCandidateAgainstThePrimaryAndItsCostCountsAsShadowSpend() {
        List<ShadowRecord> saved = new ArrayList<>();
        Recording calls = answering("four", "Score: 8");
        ShadowMirror mirror = new ShadowMirror(storeWithSpend(BigDecimal.ZERO, saved), calls.caller(), Runnable::run, CLOCK, NO_METRICS);

        mirror.mirror(policy(100, Optional.of("judge")), primary("r-1"));

        assertThat(calls.calls()).hasSize(2);
        ChatCompletionRequest judgeCall = calls.calls().get(1);
        assertThat(judgeCall.model()).isEqualTo("judge");
        assertThat(judgeCall.messages().getLast().content()).contains("What is 2+2?", "four", "4");
        assertThat(saved).singleElement().satisfies(record -> {
            assertThat(record.judgeScore()).isEqualTo(8);
            assertThat(record.judgeCostUsd()).isEqualByComparingTo("0.001");
            assertThat(record.totalCostUsd()).isEqualByComparingTo("0.002");
        });
    }

    @Test
    void noJudgeCallIsMadeWhenTheCandidateFailedOrThePrimaryHasNoOutput() {
        List<ShadowRecord> saved = new ArrayList<>();
        Recording calls = answering();
        ShadowMirror mirror = new ShadowMirror(storeWithSpend(BigDecimal.ZERO, saved), calls.caller(), Runnable::run, CLOCK, NO_METRICS);
        ShadowMirror.Primary streamed = new ShadowMirror.Primary("chat", "r-1", primary("r-1").request(), null, 120, null);

        mirror.mirror(policy(100, Optional.of("judge")), streamed);

        assertThat(calls.calls()).hasSize(1);
        assertThat(saved.getFirst().judgeScore()).isNull();
    }
}
