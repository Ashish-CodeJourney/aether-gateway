package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.credentials.CredentialDecryptionException;
import com.aether.gateway.core.domain.credentials.CredentialStorageDisabledException;
import com.aether.gateway.core.domain.credentials.ProviderCredentialSummary;
import com.aether.gateway.core.domain.credentials.ProviderCredentialVault;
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

import java.util.Map;
import java.util.concurrent.Callable;

/**
 * Issue #115: create, rotate, list and delete encrypted provider
 * credentials. The secret goes in on create/rotate and never comes back
 * out: every response is {@link ProviderCredentialDto} metadata only.
 */
@RestController
public class ProviderCredentialsAdminController {

    private final ProviderCredentialVault vault;
    private final Scheduler virtualThreadScheduler;

    public ProviderCredentialsAdminController(ProviderCredentialVault vault, Scheduler virtualThreadScheduler) {
        this.vault = vault;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    public record CreateRequest(String name, String secret) {
        @Override
        public String toString() {
            return "CreateRequest[name=" + name + "]";
        }
    }

    public record RotateRequest(String secret) {
        @Override
        public String toString() {
            return "RotateRequest";
        }
    }

    @PostMapping("/admin/provider-credentials")
    public Mono<ResponseEntity<Object>> create(@RequestBody CreateRequest request) {
        return guarded(() -> vault.create(request.name(), request.secret())
                .map(summary -> ResponseEntity.status(HttpStatus.CREATED).body((Object) toDto(summary)))
                .orElseGet(() -> problem(HttpStatus.CONFLICT, "conflict",
                        "A provider credential named '" + request.name() + "' already exists")));
    }

    @PutMapping("/admin/provider-credentials/{name}")
    public Mono<ResponseEntity<Object>> rotate(@PathVariable("name") String name, @RequestBody RotateRequest request) {
        return guarded(() -> vault.rotate(name, request.secret())
                .map(summary -> ResponseEntity.ok((Object) toDto(summary)))
                .orElseGet(() -> ResponseEntity.notFound().build()));
    }

    @GetMapping("/admin/provider-credentials")
    public Mono<ResponseEntity<Object>> list() {
        return guarded(() -> ResponseEntity.ok((Object) vault.list().stream().map(ProviderCredentialsAdminController::toDto).toList()));
    }

    @DeleteMapping("/admin/provider-credentials/{name}")
    public Mono<ResponseEntity<Object>> delete(@PathVariable("name") String name) {
        return guarded(() -> vault.delete(name) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build());
    }

    @PostMapping("/admin/provider-credentials/re-encrypt")
    public Mono<ResponseEntity<Object>> reEncrypt() {
        return guarded(() -> ResponseEntity.ok((Object) Map.of("reEncrypted", vault.reEncryptAll())));
    }

    private Mono<ResponseEntity<Object>> guarded(Callable<ResponseEntity<Object>> work) {
        return Mono.fromCallable(work)
                .subscribeOn(virtualThreadScheduler)
                .onErrorResume(IllegalArgumentException.class,
                        e -> Mono.just(problem(HttpStatus.BAD_REQUEST, "invalid_request", e.getMessage())))
                .onErrorResume(CredentialStorageDisabledException.class,
                        e -> Mono.just(problem(HttpStatus.SERVICE_UNAVAILABLE, "credential_storage_disabled", e.getMessage())))
                .onErrorResume(CredentialDecryptionException.class,
                        e -> Mono.just(problem(HttpStatus.CONFLICT, "credential_undecryptable", e.getMessage())));
    }

    private static ProviderCredentialDto toDto(ProviderCredentialSummary summary) {
        return new ProviderCredentialDto(summary.name(), summary.keyId(), summary.createdAt().toString(), summary.updatedAt().toString());
    }

    private static ResponseEntity<Object> problem(HttpStatus status, String title, String detail) {
        return ResponseEntity.status(status).body(
                new ProblemDto("https://aether.dev/problems/" + title, title, status.value(), detail));
    }
}
