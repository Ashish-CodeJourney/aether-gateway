package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.provider.ProviderProblem;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.ProviderProblemsUseCase;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Issue #198: keeps {@code aether_gateway_provider_credentials_missing}
 * in step with the provider status, on the same cadence as
 * {@link BreakerMetricsPoller}. A provider gets a series the first time
 * its credentials are found missing, and the series drops to 0 when
 * they appear (a stored credential created later, a reload).
 */
@Component
public class ProviderCredentialMetricsPoller {

    private final ProviderProblemsUseCase providerProblems;
    private final MetricsPort metricsPort;
    private final Set<String> reported = ConcurrentHashMap.newKeySet();

    public ProviderCredentialMetricsPoller(ProviderProblemsUseCase providerProblems, MetricsPort metricsPort) {
        this.providerProblems = providerProblems;
        this.metricsPort = metricsPort;
    }

    @Scheduled(fixedRate = 5000)
    public void pollProviderCredentials() {
        Set<String> missing = providerProblems.providerProblems().stream()
                .filter(problem -> problem.kind() == ProviderProblem.Kind.CREDENTIALS_MISSING)
                .map(ProviderProblem::provider)
                .collect(Collectors.toSet());
        reported.addAll(missing);
        reported.forEach(provider -> metricsPort.recordProviderCredentialsMissing(provider, missing.contains(provider)));
    }
}
