package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.RequestLogCursor;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.port.RequestLogQueryPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The console's request explorer screen: {@code GET /admin/requests?limit=&before=&beforeId=}. */
@RestController
public class RequestLogAdminController {

    private record ProblemDto(String type, String title, int status, String detail) {
    }

    private final RequestLogQueryPort requestLogQueryPort;
    private final Scheduler virtualThreadScheduler;

    public RequestLogAdminController(RequestLogQueryPort requestLogQueryPort, Scheduler virtualThreadScheduler) {
        this.requestLogQueryPort = requestLogQueryPort;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @GetMapping("/admin/requests")
    public Mono<ResponseEntity<Object>> recent(
            @RequestParam(value = "limit", defaultValue = "100") int limit,
            @RequestParam(value = "before", required = false) String before,
            @RequestParam(value = "beforeId", required = false) String beforeId) {
        return Mono.fromCallable(() -> page(cursor(before, beforeId), limit))
                .subscribeOn(virtualThreadScheduler)
                .map(entries -> ResponseEntity.ok((Object) entries.stream()
                        .map(e -> new RequestLogEntryDto(
                                e.id().toString(), e.apiKeyId().toString(), e.routeAlias(), e.provider(), e.model(),
                                e.streamed(), e.cacheOutcome(), e.similarity(), e.inputTokens(), e.outputTokens(),
                                e.costUsd(), e.savedUsd(), e.ttfbMs(), e.totalMs(), e.status(), e.errorCode(), e.createdAt(),
                                e.tier(), e.tierClassified(), e.abArm(), e.customerId(), e.featureId(),
                                e.linkedRequestId() == null ? null : e.linkedRequestId().toString()))
                        .toList()))
                .onErrorResume(IllegalArgumentException.class, RequestLogAdminController::badRequest)
                .onErrorResume(DateTimeParseException.class, RequestLogAdminController::badRequest);
    }

    private List<RequestLogEntry> page(Optional<RequestLogCursor> cursor, int limit) {
        return cursor.map(c -> requestLogQueryPort.olderThan(c, limit)).orElseGet(() -> requestLogQueryPort.recent(limit));
    }

    private static Optional<RequestLogCursor> cursor(String before, String beforeId) {
        if (before == null && beforeId == null) {
            return Optional.empty();
        }
        if (before == null || beforeId == null) {
            throw new IllegalArgumentException("before and beforeId must be given together");
        }
        return Optional.of(new RequestLogCursor(Instant.parse(before), UUID.fromString(beforeId)));
    }

    private static Mono<ResponseEntity<Object>> badRequest(RuntimeException e) {
        return Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST).body((Object) new ProblemDto(
                "https://aether.dev/problems/invalid_request", "invalid_request", HttpStatus.BAD_REQUEST.value(), e.getMessage())));
    }
}
