package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.PayloadLimits;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.PayloadLimitsStorePort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/** Issue #35: per-key limits on tool result size, image bytes and message count, with reject or trim on breach. */
@RestController
public class PayloadLimitsAdminController {

    public record PayloadLimitsDto(Integer maxToolResultBytes, Integer maxMessages, String action, Integer keepRecentTurns, Long maxImageBytes) {
    }

    private final PayloadLimitsStorePort store;
    private final ApiKeyAdminPort apiKeyAdminPort;
    private final Scheduler virtualThreadScheduler;

    public PayloadLimitsAdminController(PayloadLimitsStorePort store, ApiKeyAdminPort apiKeyAdminPort, Scheduler virtualThreadScheduler) {
        this.store = store;
        this.apiKeyAdminPort = apiKeyAdminPort;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @GetMapping("/admin/api-keys/{id}/payload-limits")
    public Mono<ResponseEntity<Object>> limits(@PathVariable("id") String id) {
        return Mono.fromCallable(() -> existingKey(id).flatMap(store::find))
                .subscribeOn(virtualThreadScheduler)
                .map(limits -> limits.map(found -> ResponseEntity.ok((Object) toDto(found)))
                        .orElseGet(() -> ResponseEntity.notFound().build()))
                .onErrorResume(IllegalArgumentException.class, PayloadLimitsAdminController::badRequest);
    }

    @PutMapping("/admin/api-keys/{id}/payload-limits")
    public Mono<ResponseEntity<Object>> update(@PathVariable("id") String id, @RequestBody PayloadLimitsDto request) {
        return Mono.fromCallable(() -> {
                    PayloadLimits limits = toLimits(request);
                    return existingKey(id).map(keyId -> {
                        store.save(keyId, limits);
                        return limits;
                    });
                })
                .subscribeOn(virtualThreadScheduler)
                .map(limits -> limits.map(stored -> ResponseEntity.ok((Object) toDto(stored)))
                        .orElseGet(() -> ResponseEntity.notFound().build()))
                .onErrorResume(IllegalArgumentException.class, PayloadLimitsAdminController::badRequest);
    }

    private Optional<String> existingKey(String id) {
        String keyId = UUID.fromString(id).toString();
        return apiKeyAdminPort.list().stream().map(ApiKeySummary::id).filter(keyId::equals).findFirst();
    }

    private static PayloadLimits toLimits(PayloadLimitsDto request) {
        return new PayloadLimits(request.maxToolResultBytes(), request.maxMessages(), action(request.action()),
                request.keepRecentTurns() == null ? 0 : request.keepRecentTurns(), request.maxImageBytes());
    }

    private static PayloadLimits.OverLimitAction action(String wire) {
        if (wire == null) {
            return PayloadLimits.OverLimitAction.REJECT;
        }
        return Arrays.stream(PayloadLimits.OverLimitAction.values())
                .filter(candidate -> candidate.name().equalsIgnoreCase(wire.trim()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("action must be \"reject\" or \"trim\""));
    }

    private static PayloadLimitsDto toDto(PayloadLimits limits) {
        return new PayloadLimitsDto(limits.maxToolResultBytes(), limits.maxMessages(),
                limits.action().name().toLowerCase(Locale.ROOT), limits.keepRecentTurns(), limits.maxImageBytes());
    }

    private static Mono<ResponseEntity<Object>> badRequest(IllegalArgumentException e) {
        return Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST).body((Object) new ProblemDto(
                "https://aether.dev/problems/invalid_request", "invalid_request", HttpStatus.BAD_REQUEST.value(), e.getMessage())));
    }
}
