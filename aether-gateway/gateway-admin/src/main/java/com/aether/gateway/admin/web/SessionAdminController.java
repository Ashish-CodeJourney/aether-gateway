package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.SessionLimits;
import com.aether.gateway.core.domain.SessionSummary;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.SessionLimitsPort;
import com.aether.gateway.core.port.SessionQueryPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

@RestController
public class SessionAdminController {

    public record SessionSummaryDto(
            String sessionId, long turns, long inputTokens, long outputTokens, long totalTokens,
            BigDecimal costUsd, Instant startedAt, Instant lastActivityAt, long durationMs) {
    }

    public record SessionTurnDto(
            String requestId, Instant createdAt, String routeAlias, String model, String provider, String status,
            String errorCode, Integer inputTokens, Integer outputTokens, BigDecimal costUsd, Integer totalMs,
            List<String> toolCalls) {
    }

    public record SessionTimelineDto(String sessionId, List<SessionTurnDto> turns) {
    }

    public record SessionLimitsDto(BigDecimal maxSpendUsd, Long maxTurns, Long maxTokens, Integer toolLoopThreshold) {
    }

    private record ProblemDto(String type, String title, int status, String detail) {
    }

    private final SessionQueryPort sessionQueryPort;
    private final SessionLimitsPort sessionLimitsPort;
    private final ApiKeyAdminPort apiKeyAdminPort;
    private final Scheduler virtualThreadScheduler;

    public SessionAdminController(
            SessionQueryPort sessionQueryPort, SessionLimitsPort sessionLimitsPort, ApiKeyAdminPort apiKeyAdminPort,
            Scheduler virtualThreadScheduler) {
        this.sessionQueryPort = sessionQueryPort;
        this.sessionLimitsPort = sessionLimitsPort;
        this.apiKeyAdminPort = apiKeyAdminPort;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @GetMapping("/admin/api-keys/{id}/sessions")
    public Mono<ResponseEntity<Object>> sessions(
            @PathVariable("id") String id, @RequestParam(value = "limit", defaultValue = "50") int limit) {
        return Mono.fromCallable(() -> sessionQueryPort.sessions(UUID.fromString(id), limit))
                .subscribeOn(virtualThreadScheduler)
                .map(summaries -> ResponseEntity.ok((Object) summaries.stream().map(SessionAdminController::toDto).toList()))
                .onErrorResume(IllegalArgumentException.class, SessionAdminController::badRequest);
    }

    @GetMapping("/admin/api-keys/{id}/sessions/{sessionId}")
    public Mono<ResponseEntity<Object>> timeline(@PathVariable("id") String id, @PathVariable("sessionId") String sessionId) {
        return Mono.fromCallable(() -> sessionQueryPort.timeline(UUID.fromString(id), sessionId))
                .subscribeOn(virtualThreadScheduler)
                .map(turns -> turns.isEmpty()
                        ? ResponseEntity.notFound().build()
                        : ResponseEntity.ok((Object) new SessionTimelineDto(sessionId, turns.stream().map(SessionAdminController::toDto).toList())))
                .onErrorResume(IllegalArgumentException.class, SessionAdminController::badRequest);
    }

    @GetMapping("/admin/api-keys/{id}/session-limits")
    public Mono<ResponseEntity<Object>> limits(@PathVariable("id") String id) {
        return Mono.fromCallable(() -> existingKey(id).map(sessionLimitsPort::limitsFor))
                .subscribeOn(virtualThreadScheduler)
                .map(limits -> limits.map(found -> ResponseEntity.ok((Object) toDto(found)))
                        .orElseGet(() -> ResponseEntity.notFound().build()))
                .onErrorResume(IllegalArgumentException.class, SessionAdminController::badRequest);
    }

    @PutMapping("/admin/api-keys/{id}/session-limits")
    public Mono<ResponseEntity<Object>> updateLimits(@PathVariable("id") String id, @RequestBody SessionLimitsDto request) {
        return Mono.fromCallable(() -> {
                    SessionLimits limits = validated(request);
                    return existingKey(id).map(keyId -> {
                        sessionLimitsPort.update(keyId, limits);
                        return limits;
                    });
                })
                .subscribeOn(virtualThreadScheduler)
                .map(limits -> limits.map(stored -> ResponseEntity.ok((Object) toDto(stored)))
                        .orElseGet(() -> ResponseEntity.notFound().build()))
                .onErrorResume(IllegalArgumentException.class, SessionAdminController::badRequest);
    }

    private Optional<String> existingKey(String id) {
        String keyId = UUID.fromString(id).toString();
        return apiKeyAdminPort.list().stream().map(ApiKeySummary::id).filter(keyId::equals).findFirst();
    }

    private static SessionLimits validated(SessionLimitsDto request) {
        boolean anyNegative = Stream.of(
                        request.maxSpendUsd() == null ? null : request.maxSpendUsd().signum(),
                        request.maxTurns() == null ? null : Long.signum(request.maxTurns()),
                        request.maxTokens() == null ? null : Long.signum(request.maxTokens()),
                        request.toolLoopThreshold() == null ? null : Integer.signum(request.toolLoopThreshold()))
                .anyMatch(sign -> sign != null && sign < 0);
        if (anyNegative) {
            throw new IllegalArgumentException("Session limits must not be negative");
        }
        return new SessionLimits(request.maxSpendUsd(), request.maxTurns(), request.maxTokens(), request.toolLoopThreshold());
    }

    private static Mono<ResponseEntity<Object>> badRequest(IllegalArgumentException e) {
        return Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST).body((Object) new ProblemDto(
                "https://aether.dev/problems/invalid_request", "invalid_request", HttpStatus.BAD_REQUEST.value(), e.getMessage())));
    }

    private static SessionSummaryDto toDto(SessionSummary s) {
        return new SessionSummaryDto(
                s.sessionId(), s.turns(), s.inputTokens(), s.outputTokens(), s.totalTokens(),
                s.costUsd(), s.startedAt(), s.lastActivityAt(), s.durationMs());
    }

    private static SessionTurnDto toDto(RequestLogEntry e) {
        return new SessionTurnDto(
                e.id().toString(), e.createdAt(), e.routeAlias(), e.model(), e.provider(), e.status(),
                e.errorCode(), e.inputTokens(), e.outputTokens(), e.costUsd(), e.totalMs(), e.toolCalls());
    }

    private static SessionLimitsDto toDto(SessionLimits limits) {
        return new SessionLimitsDto(limits.maxSpendUsd(), limits.maxTurns(), limits.maxTokens(), limits.toolLoopThreshold());
    }
}
