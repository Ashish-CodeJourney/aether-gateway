package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiMode;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.core.port.PiiPolicyAdminPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.util.Optional;
import java.util.stream.Collectors;

@RestController
public class PiiPolicyAdminController {

    private final PiiPolicyAdminPort piiPolicyAdminPort;
    private final Scheduler virtualThreadScheduler;

    public PiiPolicyAdminController(PiiPolicyAdminPort piiPolicyAdminPort, Scheduler virtualThreadScheduler) {
        this.piiPolicyAdminPort = piiPolicyAdminPort;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @GetMapping("/admin/api-keys/{id}/pii-policy")
    public Mono<ResponseEntity<Object>> read(@PathVariable("id") String id) {
        return Mono.fromCallable(() -> piiPolicyAdminPort.find(id))
                .subscribeOn(virtualThreadScheduler)
                .map(PiiPolicyAdminController::toResponse);
    }

    @PutMapping("/admin/api-keys/{id}/pii-policy")
    public Mono<ResponseEntity<Object>> update(@PathVariable("id") String id, @RequestBody PiiPolicyDto request) {
        return Mono.fromCallable(() -> {
                    PiiPolicy policy = toPolicy(request);
                    return piiPolicyAdminPort.update(id, policy) ? Optional.of(policy) : Optional.<PiiPolicy>empty();
                })
                .subscribeOn(virtualThreadScheduler)
                .map(PiiPolicyAdminController::toResponse)
                .onErrorResume(IllegalArgumentException.class,
                        e -> Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST).<Object>body(e.getMessage())));
    }

    private static PiiPolicy toPolicy(PiiPolicyDto request) {
        if (request.mode() == null) {
            throw new IllegalArgumentException("mode is required: one of off, redact, mask, block");
        }
        PiiMode mode = PiiMode.parse(request.mode());
        if (request.categories() == null) {
            return PiiPolicy.of(mode);
        }
        return new PiiPolicy(mode, request.categories().stream().map(PiiCategory::parse).collect(Collectors.toUnmodifiableSet()));
    }

    private static ResponseEntity<Object> toResponse(Optional<PiiPolicy> policy) {
        return policy.<ResponseEntity<Object>>map(p -> ResponseEntity.ok(toDto(p)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private static PiiPolicyDto toDto(PiiPolicy policy) {
        return new PiiPolicyDto(policy.mode().wireName(), policy.categories().stream().sorted().map(Enum::name).toList());
    }
}
