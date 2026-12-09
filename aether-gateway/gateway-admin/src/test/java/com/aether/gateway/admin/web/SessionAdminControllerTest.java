package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.SessionLimits;
import com.aether.gateway.core.domain.SessionSummary;
import com.aether.gateway.core.port.SessionLimitsPort;
import com.aether.gateway.core.port.SessionQueryPort;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;

class SessionAdminControllerTest {

    private static final UUID KEY = UUID.fromString("6a2f4c1e-0000-4000-8000-000000000001");
    private static final Instant START = Instant.parse("2026-11-30T10:00:00Z");

    private record FakeSessions(List<SessionSummary> summaries, List<RequestLogEntry> timeline) implements SessionQueryPort {
        @Override
        public List<SessionSummary> sessions(UUID apiKeyId, int limit) {
            return apiKeyId.equals(KEY) ? summaries.stream().limit(limit).toList() : List.of();
        }

        @Override
        public List<RequestLogEntry> timeline(UUID apiKeyId, String sessionId) {
            return apiKeyId.equals(KEY) && "run-1".equals(sessionId) ? timeline : List.of();
        }
    }

    private static final class FakeLimits implements SessionLimitsPort {
        private final Map<String, SessionLimits> stored = new HashMap<>();

        @Override
        public SessionLimits limitsFor(String keyId) {
            return stored.getOrDefault(keyId, SessionLimits.NONE);
        }

        @Override
        public void update(String keyId, SessionLimits limits) {
            stored.put(keyId, limits);
        }
    }

    private static RequestLogEntry turn(Instant at, String model, List<String> toolCalls) {
        return new RequestLogEntry(
                UUID.randomUUID(), KEY, null, "agent", "anthropic-main", model, null, null, false, "MISS", null,
                100, 20, new BigDecimal("0.001500"), BigDecimal.ZERO, 50, 400, 1, List.of(), "OK", null, at,
                "run-1", toolCalls);
    }

    private final FakeLimits limits = new FakeLimits();

    private WebTestClient client() {
        var sessions = new FakeSessions(
                List.of(new SessionSummary("run-1", 2, 200, 40, new BigDecimal("0.003000"), START, START.plusSeconds(90))),
                List.of(turn(START, "claude-haiku-5-5", List.of()), turn(START.plusSeconds(90), "claude-sonnet-5", List.of("search", "fetch")).withToolResultFlags(List.of("ignore_instructions"))));
        ApiKeyAdminPort keys = mock(ApiKeyAdminPort.class);
        when(keys.list()).thenReturn(List.of(new ApiKeySummary(KEY.toString(), "agent", "aeth_abc", List.of(), null, null, null, null, true, START)));
        return WebTestClient.bindToController(new SessionAdminController(sessions, limits, keys, Schedulers.immediate())).build();
    }

    @Test
    void listsAKeysSessionsWithTheirTotals() {
        client().get().uri("/admin/api-keys/{id}/sessions", KEY)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].sessionId").isEqualTo("run-1")
                .jsonPath("$[0].turns").isEqualTo(2)
                .jsonPath("$[0].totalTokens").isEqualTo(240)
                .jsonPath("$[0].costUsd").isEqualTo(0.003)
                .jsonPath("$[0].durationMs").isEqualTo(90_000)
                .jsonPath("$[0].startedAt").isEqualTo("2026-11-30T10:00:00Z");
    }

    @Test
    void theSessionListHonoursTheLimit() {
        client().get().uri("/admin/api-keys/{id}/sessions?limit=0", KEY)
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(0);
    }

    @Test
    void aSessionTimelineListsEachTurnInOrderWithItsToolCalls() {
        client().get().uri("/admin/api-keys/{id}/sessions/run-1", KEY)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.sessionId").isEqualTo("run-1")
                .jsonPath("$.turns.length()").isEqualTo(2)
                .jsonPath("$.turns[0].model").isEqualTo("claude-haiku-5-5")
                .jsonPath("$.turns[1].model").isEqualTo("claude-sonnet-5")
                .jsonPath("$.turns[1].provider").isEqualTo("anthropic-main")
                .jsonPath("$.turns[1].costUsd").isEqualTo(0.0015)
                .jsonPath("$.turns[1].toolCalls[0]").isEqualTo("search")
                .jsonPath("$.turns[1].toolCalls[1]").isEqualTo("fetch")
                .jsonPath("$.turns[0].toolResultFlags.length()").isEqualTo(0)
                .jsonPath("$.turns[1].toolResultFlags[0]").isEqualTo("ignore_instructions");
    }

    @Test
    void anUnknownSessionIsNotFound() {
        client().get().uri("/admin/api-keys/{id}/sessions/nope", KEY)
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void aKeyIdThatIsNotAUuidIsABadRequest() {
        client().get().uri("/admin/api-keys/not-a-uuid/sessions")
                .exchange()
                .expectStatus().isBadRequest();
    }

    @Test
    void sessionLimitsCanBeSetAndReadBack() {
        WebTestClient client = client();

        client.put().uri("/admin/api-keys/{id}/session-limits", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("maxSpendUsd", 2.5, "maxTurns", 20, "maxTokens", 50000, "toolLoopThreshold", 4))
                .exchange()
                .expectStatus().isOk();

        assertThat(limits.limitsFor(KEY.toString()))
                .isEqualTo(new SessionLimits(new BigDecimal("2.5"), 20L, 50_000L, 4));
        client.get().uri("/admin/api-keys/{id}/session-limits", KEY)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.maxTurns").isEqualTo(20)
                .jsonPath("$.maxSpendUsd").isEqualTo(2.5);
    }

    @Test
    void sessionLimitsForAKeyThatDoesNotExistAreNotFoundAndNotStored() {
        UUID unknown = UUID.fromString("6a2f4c1e-0000-4000-8000-0000000000ff");
        WebTestClient client = client();

        client.put().uri("/admin/api-keys/{id}/session-limits", unknown)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("maxTurns", 5))
                .exchange()
                .expectStatus().isNotFound();
        client.get().uri("/admin/api-keys/{id}/session-limits", unknown)
                .exchange()
                .expectStatus().isNotFound();

        assertThat(limits.limitsFor(unknown.toString())).isEqualTo(SessionLimits.NONE);
    }

    @Test
    void negativeLimitsAreRejected() {
        client().put().uri("/admin/api-keys/{id}/session-limits", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("maxTurns", -1))
                .exchange()
                .expectStatus().isBadRequest();

        assertThat(limits.limitsFor(KEY.toString())).isEqualTo(SessionLimits.NONE);
    }

    @Test
    void zeroIsAValidCapThatStopsEverySession() {
        client().put().uri("/admin/api-keys/{id}/session-limits", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("maxTurns", 0))
                .exchange()
                .expectStatus().isOk();

        assertThat(limits.limitsFor(KEY.toString()).maxTurns()).isZero();
    }
}
