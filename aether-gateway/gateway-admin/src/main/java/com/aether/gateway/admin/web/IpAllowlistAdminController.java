package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.IpAllowlist;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.IpAllowlistStorePort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Issue #116: the addresses or CIDR blocks a key may be used from; an empty list allows every address. */
@RestController
public class IpAllowlistAdminController {

    public record IpAllowlistDto(List<String> allowedIps) {
    }

    private final IpAllowlistStorePort store;
    private final ApiKeyAdminPort apiKeyAdminPort;
    private final Scheduler virtualThreadScheduler;

    public IpAllowlistAdminController(IpAllowlistStorePort store, ApiKeyAdminPort apiKeyAdminPort, Scheduler virtualThreadScheduler) {
        this.store = store;
        this.apiKeyAdminPort = apiKeyAdminPort;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @GetMapping("/admin/api-keys/{id}/ip-allowlist")
    public Mono<ResponseEntity<Object>> allowlist(@PathVariable("id") String id) {
        return Mono.fromCallable(() -> existingKey(id).map(store::find))
                .subscribeOn(virtualThreadScheduler)
                .map(IpAllowlistAdminController::respond)
                .onErrorResume(IllegalArgumentException.class, IpAllowlistAdminController::badRequest);
    }

    @PutMapping("/admin/api-keys/{id}/ip-allowlist")
    public Mono<ResponseEntity<Object>> update(@PathVariable("id") String id, @RequestBody IpAllowlistDto request) {
        return Mono.fromCallable(() -> {
                    IpAllowlist allowlist = IpAllowlist.of(request.allowedIps());
                    return existingKey(id).map(keyId -> {
                        store.save(keyId, allowlist);
                        return allowlist;
                    });
                })
                .subscribeOn(virtualThreadScheduler)
                .map(IpAllowlistAdminController::respond)
                .onErrorResume(IllegalArgumentException.class, IpAllowlistAdminController::badRequest);
    }

    private Optional<String> existingKey(String id) {
        String keyId = UUID.fromString(id).toString();
        return apiKeyAdminPort.list().stream().map(ApiKeySummary::id).filter(keyId::equals).findFirst();
    }

    private static ResponseEntity<Object> respond(Optional<IpAllowlist> allowlist) {
        return allowlist.map(found -> ResponseEntity.ok((Object) new IpAllowlistDto(found.entries())))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private static Mono<ResponseEntity<Object>> badRequest(IllegalArgumentException e) {
        return Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST).body((Object) new ProblemDto(
                "https://aether.dev/problems/invalid_request", "invalid_request", HttpStatus.BAD_REQUEST.value(), e.getMessage())));
    }
}
