package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ProviderBreakerStatus;
import com.aether.gateway.core.domain.provider.ProviderProblem;
import com.aether.gateway.core.port.BreakerStatusUseCase;
import com.aether.gateway.core.port.ProviderProblemsUseCase;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/** F3.8/F8.2: breaker-state observability, the primary provider-health signal this project exposes. */
@RestController
public class ProvidersController {

    private final BreakerStatusUseCase breakerStatusUseCase;
    private final ProviderProblemsUseCase providerProblemsUseCase;
    private final Scheduler virtualThreadScheduler;

    public ProvidersController(BreakerStatusUseCase breakerStatusUseCase, ProviderProblemsUseCase providerProblemsUseCase,
                               Scheduler virtualThreadScheduler) {
        this.breakerStatusUseCase = breakerStatusUseCase;
        this.providerProblemsUseCase = providerProblemsUseCase;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @GetMapping("/admin/providers/{name}/breaker")
    public Mono<ResponseEntity<Object>> breakerStatus(@PathVariable("name") String name) {
        return Mono.fromCallable(() -> breakerStatusUseCase.statusFor(name))
                .subscribeOn(virtualThreadScheduler)
                .map(maybeStatus -> maybeStatus
                        .map(this::toResponse)
                        .orElseGet(() -> ResponseEntity.notFound().build()));
    }

    /**
     * F8.2: {@code GET /admin/providers/health} - every known (provider,
     * model) pair's breaker state at once. Issue #198: each entry also
     * says whether the gateway has credentials for the provider, and
     * (issue #199) whether its address has passed the private-address
     * check, because a closed breaker on a provider that cannot be
     * called is not health.
     */
    @GetMapping("/admin/providers/health")
    public Mono<ResponseEntity<Object>> health() {
        return Mono.fromCallable(this::healthOfEveryProvider)
                .subscribeOn(virtualThreadScheduler)
                .map(entries -> ResponseEntity.ok((Object) entries));
    }

    private List<ProviderHealthDto> healthOfEveryProvider() {
        List<ProviderProblem> problems = providerProblemsUseCase.providerProblems();
        return breakerStatusUseCase.allStatuses().stream()
                .map(status -> {
                    Optional<ProviderProblem> credentials = problemOf(problems, status.provider(),
                            kind -> kind == ProviderProblem.Kind.CREDENTIALS_MISSING);
                    Optional<ProviderProblem> address = problemOf(problems, status.provider(),
                            kind -> kind != ProviderProblem.Kind.CREDENTIALS_MISSING);
                    return new ProviderHealthDto(status.provider(), status.model(), status.state().name(),
                            credentials.isPresent() ? "missing" : "ok",
                            credentials.map(ProviderProblem::detail).orElse(null),
                            address.map(problem -> problem.kind() == ProviderProblem.Kind.ADDRESS_REFUSED ? "refused" : "unverified")
                                    .orElse("ok"),
                            address.map(ProviderProblem::detail).orElse(null));
                })
                .toList();
    }

    private static Optional<ProviderProblem> problemOf(List<ProviderProblem> problems, String provider,
                                                       Predicate<ProviderProblem.Kind> ofKind) {
        return problems.stream()
                .filter(problem -> problem.provider().equals(provider) && ofKind.test(problem.kind()))
                .findFirst();
    }

    private ResponseEntity<Object> toResponse(ProviderBreakerStatus status) {
        return ResponseEntity.ok((Object) new BreakerStatusDto(status.provider(), status.model(), status.state().name()));
    }
}
