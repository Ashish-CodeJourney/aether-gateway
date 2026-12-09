package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.experiment.ArmStats;
import com.aether.gateway.core.domain.experiment.ShadowRecord;
import com.aether.gateway.core.domain.experiment.ShadowStats;
import com.aether.gateway.core.port.AbArmStatsQueryPort;
import com.aether.gateway.core.port.ShadowRecordPort;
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
import java.util.List;

/** Issue #29: the console's experiments view: A/B arms and shadowed routes side by side, and recent shadow records. */
@RestController
public class ExperimentsAdminController {

    static final int MAX_RECORDS = 200;

    public record ArmDto(String route, String arm, long requests, long errors, double errorRate, double avgLatencyMs,
                         BigDecimal costUsd, BigDecimal avgCostUsd) {
    }

    public record ShadowDto(String route, String candidateRoute, long mirrored, long errors, double errorRate, double avgLatencyMs,
                            double avgPrimaryLatencyMs, BigDecimal costUsd, long judged, Double avgJudgeScore) {
    }

    public record ExperimentsDto(List<ArmDto> abArms, List<ShadowDto> shadows) {
    }

    public record ShadowRecordDto(String id, String candidateRoute, String status, String errorCode, int primaryLatencyMs,
                                  int latencyMs, int inputTokens, int outputTokens, BigDecimal costUsd, String primaryOutput,
                                  String output, Integer judgeScore, BigDecimal judgeCostUsd, Instant createdAt) {
    }

    private final AbArmStatsQueryPort arms;
    private final ShadowRecordPort shadows;
    private final Scheduler virtualThreadScheduler;

    public ExperimentsAdminController(AbArmStatsQueryPort arms, ShadowRecordPort shadows, Scheduler virtualThreadScheduler) {
        this.arms = arms;
        this.shadows = shadows;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @GetMapping("/admin/experiments")
    public Mono<ExperimentsDto> experiments() {
        return Mono.fromCallable(() -> new ExperimentsDto(
                        arms.abArmStats().stream().map(ExperimentsAdminController::toDto).toList(),
                        shadows.shadowStats().stream().map(ExperimentsAdminController::toDto).toList()))
                .subscribeOn(virtualThreadScheduler);
    }

    @GetMapping("/admin/experiments/shadow/{route}/records")
    public Mono<ResponseEntity<Object>> records(@PathVariable("route") String route,
                                                @RequestParam(value = "limit", defaultValue = "50") int limit) {
        if (limit < 1 || limit > MAX_RECORDS) {
            return Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST).body((Object) new ProblemDto(
                    "https://aether.dev/problems/invalid_request", "invalid_request", HttpStatus.BAD_REQUEST.value(),
                    "limit must be between 1 and " + MAX_RECORDS)));
        }
        return Mono.fromCallable(() -> ResponseEntity.ok((Object) shadows.recent(route, limit).stream()
                        .map(ExperimentsAdminController::toDto).toList()))
                .subscribeOn(virtualThreadScheduler);
    }

    private static ArmDto toDto(ArmStats s) {
        return new ArmDto(s.route(), s.arm(), s.requests(), s.errors(), s.errorRate(), s.averageLatencyMs(), s.costUsd(), s.averageCostUsd());
    }

    private static ShadowDto toDto(ShadowStats s) {
        return new ShadowDto(s.route(), s.candidateRoute(), s.mirrored(), s.errors(), s.errorRate(), s.averageLatencyMs(),
                s.averagePrimaryLatencyMs(), s.costUsd(), s.judged(), s.averageJudgeScore());
    }

    private static ShadowRecordDto toDto(ShadowRecord r) {
        return new ShadowRecordDto(r.id().toString(), r.candidateRoute(), r.status(), r.errorCode(), r.primaryLatencyMs(),
                r.latencyMs(), r.inputTokens(), r.outputTokens(), r.costUsd(), r.primaryOutput(), r.output(), r.judgeScore(),
                r.judgeCostUsd(), r.createdAt());
    }
}
