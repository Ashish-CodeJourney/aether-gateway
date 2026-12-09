package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.batch.BatchJob;
import com.aether.gateway.core.domain.batch.BatchUsage;
import com.aether.gateway.core.port.BatchStorePort;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Issue #26: an API key's batch jobs, newest first, with status, request counts, reservation, usage and cost. */
@RestController
public class BatchAdminController {

    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 500;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record BatchJobDto(String id, String status, String provider, String route, String model, Instant createdAt,
                              int total, int completed, int failed, long reservedTokens, Long inputTokens, Long outputTokens,
                              BigDecimal costUsd, String customerId, String featureId) {

        static BatchJobDto of(BatchJob job, Optional<BatchUsage> usage) {
            return new BatchJobDto(job.id(), job.status(), job.provider(), job.routeAlias(), job.model(), job.createdAt(),
                    job.counts().total(), job.counts().completed(), job.counts().failed(), job.reservedTokens(),
                    usage.map(BatchUsage::inputTokens).orElse(null), usage.map(BatchUsage::outputTokens).orElse(null),
                    usage.map(BatchUsage::costUsd).orElse(null), job.attribution().customerId(), job.attribution().featureId());
        }
    }

    private final BatchStorePort store;
    private final Scheduler virtualThreadScheduler;

    public BatchAdminController(BatchStorePort store, Scheduler virtualThreadScheduler) {
        this.store = store;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @GetMapping("/admin/api-keys/{id}/batches")
    public Mono<ResponseEntity<Object>> list(@PathVariable("id") String id,
                                             @RequestParam(value = "limit", required = false) Integer limit) {
        return Mono.fromCallable(() -> {
                    String keyId = UUID.fromString(id).toString();
                    int size = Math.clamp(limit == null ? DEFAULT_LIMIT : limit, 1, MAX_LIMIT);
                    return ResponseEntity.ok((Object) store.jobsForKey(keyId, size).stream()
                            .map(job -> BatchJobDto.of(job, store.usage(job.id())))
                            .toList());
                })
                .subscribeOn(virtualThreadScheduler)
                .onErrorResume(IllegalArgumentException.class, e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .body((Object) new ProblemDto("https://aether.dev/problems/invalid_request", "invalid_request",
                                HttpStatus.BAD_REQUEST.value(), "Not an API key id: " + id))));
    }
}
