package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.provider.ProviderProblem;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.ProviderProblemsUseCase;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Issues #198, #199: keeps {@code aether_gateway_provider_credentials_missing}
 * and {@code aether_gateway_provider_address_unverified} in step with
 * the provider status, on the same cadence as {@link BreakerMetricsPoller}.
 * A provider gets a series the first time it has the problem, and the
 * series drops to 0 when the problem clears (a stored credential created
 * later, a host that starts to resolve, a reload).
 */
@Component
public class ProviderProblemMetricsPoller {

    private final ProviderProblemsUseCase providerProblems;
    private final MetricsPort metricsPort;
    private final Set<String> reportedWithoutCredentials = ConcurrentHashMap.newKeySet();
    private final Set<String> reportedWithUnverifiedAddress = ConcurrentHashMap.newKeySet();

    public ProviderProblemMetricsPoller(ProviderProblemsUseCase providerProblems, MetricsPort metricsPort) {
        this.providerProblems = providerProblems;
        this.metricsPort = metricsPort;
    }

    @Scheduled(fixedRate = 5000)
    public void pollProviderProblems() {
        List<ProviderProblem> problems = providerProblems.providerProblems();
        report(problems, problem -> problem.kind() == ProviderProblem.Kind.CREDENTIALS_MISSING,
                reportedWithoutCredentials, metricsPort::recordProviderCredentialsMissing);
        report(problems, problem -> problem.kind() != ProviderProblem.Kind.CREDENTIALS_MISSING,
                reportedWithUnverifiedAddress, metricsPort::recordProviderAddressUnverified);
    }

    private static void report(List<ProviderProblem> problems, Predicate<ProviderProblem> ofThisKind, Set<String> reported,
                               BiConsumer<String, Boolean> gauge) {
        Set<String> current = problems.stream().filter(ofThisKind).map(ProviderProblem::provider).collect(Collectors.toSet());
        reported.addAll(current);
        reported.forEach(provider -> gauge.accept(provider, current.contains(provider)));
    }
}
