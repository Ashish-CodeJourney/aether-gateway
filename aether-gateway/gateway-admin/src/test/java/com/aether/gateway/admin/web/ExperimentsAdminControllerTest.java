package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.experiment.ArmStats;
import com.aether.gateway.core.domain.experiment.ShadowRecord;
import com.aether.gateway.core.domain.experiment.ShadowStats;
import com.aether.gateway.core.port.ShadowRecordPort;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

class ExperimentsAdminControllerTest {

    private static final Instant AT = Instant.parse("2026-12-09T10:00:00Z");

    private static final ShadowRecord RECORD = new ShadowRecord(UUID.fromString("00000000-0000-4000-8000-000000000001"),
            "chat", "chat-v2", "key-1", "OK", null, 120, 80, 10, 5, new BigDecimal("0.0010"), "Paris", "Paris.", 7,
            new BigDecimal("0.0001"), AT);

    private static final ShadowRecordPort SHADOWS = new ShadowRecordPort() {
        @Override
        public void save(ShadowRecord record) {
        }

        @Override
        public BigDecimal spentSince(String route, Instant since) {
            return BigDecimal.ZERO;
        }

        @Override
        public List<ShadowRecord> recent(String route, int limit) {
            return "chat".equals(route) ? List.of(RECORD).subList(0, Math.min(1, limit)) : List.of();
        }

        @Override
        public int deleteOlderThan(Instant cutoff) {
            return 0;
        }

        @Override
        public List<ShadowStats> shadowStats() {
            return List.of(new ShadowStats("chat", "chat-v2", 4, 1, 400, 800, new BigDecimal("0.0040"), 2, 15));
        }
    };

    private WebTestClient client() {
        var controller = new ExperimentsAdminController(
                () -> List.of(new ArmStats("chat-ab", "control", 4, 1, 400, new BigDecimal("0.020"))),
                SHADOWS, Schedulers.immediate());
        return WebTestClient.bindToController(controller).build();
    }

    @Test
    void listsEachAbArmWithItsErrorRateLatencyAndCost() {
        client().get().uri("/admin/experiments").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.abArms[0].route").isEqualTo("chat-ab")
                .jsonPath("$.abArms[0].arm").isEqualTo("control")
                .jsonPath("$.abArms[0].requests").isEqualTo(4)
                .jsonPath("$.abArms[0].errorRate").isEqualTo(0.25)
                .jsonPath("$.abArms[0].avgLatencyMs").isEqualTo(100.0)
                .jsonPath("$.abArms[0].costUsd").isEqualTo(0.020)
                .jsonPath("$.abArms[0].avgCostUsd").isEqualTo(0.005);
    }

    @Test
    void listsEachShadowedRouteAgainstItsCandidateWithTheJudgesAverage() {
        client().get().uri("/admin/experiments").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.shadows[0].route").isEqualTo("chat")
                .jsonPath("$.shadows[0].candidateRoute").isEqualTo("chat-v2")
                .jsonPath("$.shadows[0].mirrored").isEqualTo(4)
                .jsonPath("$.shadows[0].errorRate").isEqualTo(0.25)
                .jsonPath("$.shadows[0].avgLatencyMs").isEqualTo(100.0)
                .jsonPath("$.shadows[0].avgPrimaryLatencyMs").isEqualTo(200.0)
                .jsonPath("$.shadows[0].costUsd").isEqualTo(0.0040)
                .jsonPath("$.shadows[0].judged").isEqualTo(2)
                .jsonPath("$.shadows[0].avgJudgeScore").isEqualTo(7.5);
    }

    @Test
    void listsARoutesRecentShadowRecords() {
        client().get().uri("/admin/experiments/shadow/chat/records?limit=5").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].id").isEqualTo("00000000-0000-4000-8000-000000000001")
                .jsonPath("$[0].candidateRoute").isEqualTo("chat-v2")
                .jsonPath("$[0].status").isEqualTo("OK")
                .jsonPath("$[0].latencyMs").isEqualTo(80)
                .jsonPath("$[0].primaryLatencyMs").isEqualTo(120)
                .jsonPath("$[0].output").isEqualTo("Paris.")
                .jsonPath("$[0].primaryOutput").isEqualTo("Paris")
                .jsonPath("$[0].judgeScore").isEqualTo(7)
                .jsonPath("$[0].apiKeyId").doesNotExist();
    }

    @Test
    void aLimitOutsideOneToTwoHundredIsRejected() {
        client().get().uri("/admin/experiments/shadow/chat/records?limit=0").exchange().expectStatus().isBadRequest();
        client().get().uri("/admin/experiments/shadow/chat/records?limit=201").exchange().expectStatus().isBadRequest();
    }
}
