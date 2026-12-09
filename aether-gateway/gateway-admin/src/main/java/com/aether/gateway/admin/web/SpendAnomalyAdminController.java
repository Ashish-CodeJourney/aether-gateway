package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.anomaly.AnomalyAction;
import com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor;
import com.aether.gateway.core.domain.anomaly.SpendAnomalySettings;
import com.aether.gateway.core.domain.anomaly.SpendAnomalyState;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.SpendAnomalyStorePort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Issue #116: per-key spend anomaly detection. PUT watches a key
 * ({@code anomaly_action} alert or block, optional multiplier and
 * floor), GET reads its settings and pause state, DELETE stops watching,
 * and POST .../unpause lets a key paused in block mode serve again.
 */
@RestController
public class SpendAnomalyAdminController {

    static final BigDecimal DEFAULT_MULTIPLIER = new BigDecimal("5");
    static final BigDecimal DEFAULT_MIN_SPEND_USD = BigDecimal.ONE;

    public record SpendAnomalyRequestDto(String anomalyAction, BigDecimal multiplier, BigDecimal minSpendUsd) {
    }

    public record SpendAnomalyDto(
            String anomalyAction, BigDecimal multiplier, BigDecimal minSpendUsd, boolean paused,
            Instant pausedAt, Instant resumedAt, int alertCount, Instant lastAlertAt) {

        static SpendAnomalyDto of(SpendAnomalyState state) {
            return new SpendAnomalyDto(state.settings().action().wireName(), state.settings().multiplier(),
                    state.settings().minSpendUsd(), state.paused(), state.pausedAt(), state.resumedAt(),
                    state.alertCount(), state.lastAlertAt());
        }
    }

    private final SpendAnomalyStorePort store;
    private final SpendAnomalyMonitor monitor;
    private final ApiKeyAdminPort apiKeyAdminPort;
    private final Scheduler virtualThreadScheduler;

    public SpendAnomalyAdminController(
            SpendAnomalyStorePort store, SpendAnomalyMonitor monitor, ApiKeyAdminPort apiKeyAdminPort, Scheduler virtualThreadScheduler) {
        this.store = store;
        this.monitor = monitor;
        this.apiKeyAdminPort = apiKeyAdminPort;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @GetMapping("/admin/api-keys/{id}/spend-anomaly")
    public Mono<ResponseEntity<Object>> read(@PathVariable("id") String id) {
        return run(() -> existingKey(id).flatMap(store::find));
    }

    @PutMapping("/admin/api-keys/{id}/spend-anomaly")
    public Mono<ResponseEntity<Object>> update(@PathVariable("id") String id, @RequestBody SpendAnomalyRequestDto request) {
        return run(() -> {
            var settings = new SpendAnomalySettings(
                    AnomalyAction.parse(request.anomalyAction()),
                    request.multiplier() != null ? request.multiplier() : DEFAULT_MULTIPLIER,
                    request.minSpendUsd() != null ? request.minSpendUsd() : DEFAULT_MIN_SPEND_USD);
            return existingKey(id).flatMap(keyId -> {
                store.configure(keyId, settings);
                return store.find(keyId);
            });
        });
    }

    @PostMapping("/admin/api-keys/{id}/spend-anomaly/unpause")
    public Mono<ResponseEntity<Object>> unpause(@PathVariable("id") String id) {
        return run(() -> existingKey(id).flatMap(keyId -> {
            monitor.unpause(keyId);
            return store.find(keyId);
        }));
    }

    @DeleteMapping("/admin/api-keys/{id}/spend-anomaly")
    public Mono<ResponseEntity<Object>> remove(@PathVariable("id") String id) {
        return Mono.fromCallable(() -> existingKey(id)
                        .map(keyId -> {
                            store.remove(keyId);
                            return ResponseEntity.noContent().build();
                        })
                        .orElseGet(() -> ResponseEntity.notFound().build()))
                .subscribeOn(virtualThreadScheduler)
                .onErrorResume(IllegalArgumentException.class, SpendAnomalyAdminController::badRequest);
    }

    private Mono<ResponseEntity<Object>> run(java.util.concurrent.Callable<Optional<SpendAnomalyState>> action) {
        return Mono.fromCallable(action)
                .subscribeOn(virtualThreadScheduler)
                .map(state -> state.map(found -> ResponseEntity.ok((Object) SpendAnomalyDto.of(found)))
                        .orElseGet(() -> ResponseEntity.notFound().build()))
                .onErrorResume(IllegalArgumentException.class, SpendAnomalyAdminController::badRequest);
    }

    private Optional<String> existingKey(String id) {
        String keyId = UUID.fromString(id).toString();
        return apiKeyAdminPort.list().stream().map(ApiKeySummary::id).filter(keyId::equals).findFirst();
    }

    private static Mono<ResponseEntity<Object>> badRequest(IllegalArgumentException e) {
        return Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST).body((Object) new ProblemDto(
                "https://aether.dev/problems/invalid_request", "invalid_request", HttpStatus.BAD_REQUEST.value(), e.getMessage())));
    }
}
