package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.credentials.ProviderCredentialVault;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.domain.provider.ProviderDefinition;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.starter.AetherProperties;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.CircuitSettings;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * What the application's routing file and settings say, read once per
 * context.
 */
record ApplicationRouting(List<ProviderDefinition> providers, Map<String, RouteConfig> routes, Map<String, TimeoutOverrides> timeouts,
                          AetherProperties settings, CircuitSettings circuit, int maxConcurrentCalls, Optional<CostModelPort> prices,
                          Secrets secrets) {

    static ApplicationRouting of(ApplicationContext context, TestRouting file) {
        AetherProperties settings = context.getBean(AetherProperties.class);
        List<ProviderDefinition> providers = file.providers();
        Map<String, TimeoutOverrides> timeouts = new LinkedHashMap<>();
        providers.forEach(provider -> timeouts.put(provider.name(), file.timeoutsFor(provider.name())));
        return new ApplicationRouting(providers, file.allRoutes(), timeouts, settings,
                circuitOf(context.getBean(CircuitBreakerRegistry.class).getDefaultConfig()),
                context.getBean(BulkheadRegistry.class).getDefaultConfig().getMaxConcurrentCalls(),
                Optional.ofNullable(context.getBeanProvider(CostModelPort.class).getIfUnique()),
                secretsOf(context, providers));
    }

    /** A gateway for one test on these routes, whose providers are made by {@code provider} from their names. */
    AetherTestGateway gateway(Function<String, ProviderAdapter> provider) {
        AetherTestGateway.Builder gateway = AetherTestGateway.builder()
                .maxRetriesPerProvider(settings.routing().resilience().retriesPerProvider())
                .maxRetryAfterWait(settings.routing().resilience().maxRetryAfterWait())
                .upstreamTimeouts(settings.routing().timeouts().limits())
                .circuitBreaker(circuit)
                .maxConcurrentCalls(maxConcurrentCalls);
        providers.forEach(definition -> gateway.provider(provider.apply(definition.name())));
        routes.values().forEach(gateway::route);
        timeouts.forEach(gateway::providerTimeouts);
        prices.ifPresent(gateway::costModel);
        return gateway.build();
    }

    private static CircuitSettings circuitOf(CircuitBreakerConfig config) {
        return new CircuitSettings(config.getSlidingWindowSize(), config.getMinimumNumberOfCalls(), Math.round(config.getFailureRateThreshold()),
                Duration.ofMillis(config.getWaitIntervalFunctionInOpenState().apply(1)), config.getPermittedNumberOfCallsInHalfOpenState());
    }

    private static Secrets secretsOf(ApplicationContext context, List<ProviderDefinition> providers) {
        Map<String, String> variables = context.getBeanProvider(ProviderAdapterContext.class).stream().findFirst()
                .map(ProviderAdapterContext::environment)
                .orElseGet(System::getenv);
        Secrets settings = Secrets.in((ConfigurableEnvironment) context.getEnvironment()).andIn(variables);
        Secrets withKeys = providers.stream().flatMap(ApplicationRouting::credentialVariables).distinct()
                .reduce(settings, (all, name) -> all.andCredential(name, variables.get(name)), (first, second) -> second);
        return providers.stream().map(ProviderDefinition::credentialsRef).filter(Objects::nonNull).distinct()
                .reduce(withKeys, (all, reference) -> all.andCredential(reference, storedCredential(context, reference).orElse(null)), (first, second) -> second);
    }

    /** Empty when it cannot be read on this machine: then no provider can be called with it either, so no recording can hold it. */
    private static Optional<String> storedCredential(ApplicationContext context, String reference) {
        try {
            return context.getBean(ProviderCredentialVault.class).reveal(reference);
        } catch (RuntimeException unreadableHere) {
            return Optional.empty();
        }
    }

    private static Stream<String> credentialVariables(ProviderDefinition provider) {
        Stream<String> cloud = provider.cloud() == null ? Stream.empty() : Stream.of(provider.cloud().awsAccessKeyIdEnvVar(),
                provider.cloud().awsSecretAccessKeyEnvVar(), provider.cloud().awsSessionTokenEnvVar(), provider.cloud().serviceAccountEnvVar());
        Stream<String> azure = provider.azure() == null ? Stream.empty() : Stream.of(provider.azure().clientSecretEnvVar());
        return Stream.of(Stream.of(provider.apiKeyEnvVar()), cloud, azure).flatMap(Function.identity()).filter(Objects::nonNull);
    }
}
