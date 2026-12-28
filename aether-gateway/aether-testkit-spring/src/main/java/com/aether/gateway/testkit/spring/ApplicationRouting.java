package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.credentials.ProviderCredentialVault;
import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.domain.provider.ProviderDefinition;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.router.routing.AllowedProviderHosts;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.router.routing.RoutingLoadOptions;
import com.aether.gateway.router.routing.RoutingPolicyRepository;
import com.aether.gateway.starter.AetherProperties;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.CircuitSettings;
import com.aether.gateway.testkit.MockLlm;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * What the application's routing file and settings say, read once per
 * context the way the starter reads them, except that no host is looked
 * up and no key is asked for.
 */
record ApplicationRouting(List<ProviderDefinition> providers, Map<String, RouteConfig> routes, Map<String, TimeoutOverrides> timeouts,
                          AetherProperties settings, CircuitSettings circuit, int maxConcurrentCalls, Optional<CostModelPort> prices,
                          List<String> secrets) {

    static ApplicationRouting of(ApplicationContext context) {
        AetherProperties settings = context.getBean(AetherProperties.class);
        StandIns standIns = new StandIns(context.getBeanProvider(ProviderAdapterFactory.class).stream().findAny().isPresent());
        RoutingPolicyRepository file = load(context, settings, standIns);
        Map<String, TimeoutOverrides> timeouts = new LinkedHashMap<>();
        standIns.named.forEach(provider -> timeouts.put(provider.name(), file.timeoutsFor(provider.name())));
        return new ApplicationRouting(List.copyOf(standIns.named), file.allRoutes(), timeouts, settings,
                circuitOf(context.getBean(CircuitBreakerRegistry.class).getDefaultConfig()),
                context.getBean(BulkheadRegistry.class).getDefaultConfig().getMaxConcurrentCalls(),
                Optional.ofNullable(context.getBeanProvider(CostModelPort.class).getIfUnique()),
                secretsOf(context, standIns.named));
    }

    /** A gateway for one test on these routes, whose providers are made by {@code provider} from their names. */
    AetherTestGateway gateway(Function<String, ProviderAdapter> provider) {
        AetherTestGateway.Builder gateway = AetherTestGateway.builder()
                .maxRetriesPerProvider(settings.routing().resilience().retriesPerProvider())
                .upstreamTimeouts(settings.routing().timeouts().limits())
                .circuitBreaker(circuit)
                .maxConcurrentCalls(maxConcurrentCalls);
        providers.forEach(definition -> gateway.provider(provider.apply(definition.name())));
        routes.values().forEach(gateway::route);
        timeouts.forEach(gateway::providerTimeouts);
        prices.ifPresent(gateway::costModel);
        return gateway.build();
    }

    private static RoutingPolicyRepository load(ApplicationContext context, AetherProperties settings, StandIns standIns) {
        ProviderAdapterContext noKeysAndNoFiles = new ProviderAdapterContext(Map.of(), Path.of(""), Clock.systemUTC(), (description, url) -> {
        });
        Path file = copyOf(context.getResource(settings.routing().location()), settings.routing().location());
        try {
            return new RoutingPolicyRepository(file,
                    provider -> new ProviderAdapterResolver(List.of(), standIns, noKeysAndNoFiles, reference -> Optional.empty()).withApiKey(provider, null),
                    RoutingLoadOptions.defaults()
                            .allowing(AllowedProviderHosts.of(settings.security().allowedProviderHosts()))
                            .resolvingPlaceholdersWith(name -> Optional.ofNullable(context.getEnvironment().getProperty(name)))
                            .allowingOnlyPlaceholders(settings.security().allowedRoutingPlaceholders())
                            .withoutResolvingHosts()
                            .reportingWarningsTo(warning -> {
                            }));
        } finally {
            delete(file);
        }
    }

    private static Path copyOf(Resource resource, String location) {
        if (!resource.exists()) {
            throw new IllegalStateException("@AetherSpringTest puts its mocks behind the providers of the application's routing file, and there is none at "
                    + location + ". Set aether.routing.location, or add the file.");
        }
        try (InputStream content = resource.getInputStream()) {
            Path copy = Files.createTempFile("aether-testkit-", ".yaml");
            Files.copy(content, copy, StandardCopyOption.REPLACE_EXISTING);
            return copy;
        } catch (IOException unreadable) {
            throw new UncheckedIOException("The routing file at " + location + " cannot be read", unreadable);
        }
    }

    private static void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException left) {
            file.toFile().deleteOnExit();
        }
    }

    private static CircuitSettings circuitOf(CircuitBreakerConfig config) {
        return new CircuitSettings(config.getSlidingWindowSize(), config.getMinimumNumberOfCalls(), Math.round(config.getFailureRateThreshold()),
                Duration.ofMillis(config.getWaitIntervalFunctionInOpenState().apply(1)), config.getPermittedNumberOfCallsInHalfOpenState());
    }

    private static List<String> secretsOf(ApplicationContext context, List<ProviderDefinition> providers) {
        Map<String, String> variables = context.getBeanProvider(ProviderAdapterContext.class).stream().findFirst()
                .map(ProviderAdapterContext::environment)
                .orElseGet(System::getenv);
        Stream<String> named = providers.stream().flatMap(ApplicationRouting::credentialVariables).map(variables::get);
        Stream<String> stored = providers.stream().map(ProviderDefinition::credentialsRef).filter(Objects::nonNull)
                .flatMap(reference -> storedCredential(context, reference).stream());
        Stream<String> settings = Secrets.in((ConfigurableEnvironment) context.getEnvironment()).stream();
        return Secrets.usable(Stream.of(named, stored, settings, Secrets.in(variables).stream()).flatMap(Function.identity()));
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

    /** Takes the place of the providers of the file, whatever their type, and remembers what the file says about each. */
    private static final class StandIns implements ProviderAdapterFactory {

        private final boolean applicationHasItsOwnTypes;
        private final List<ProviderDefinition> named = new ArrayList<>();

        private StandIns(boolean applicationHasItsOwnTypes) {
            this.applicationHasItsOwnTypes = applicationHasItsOwnTypes;
        }

        @Override
        public Optional<ProviderAdapter> create(ProviderDefinition provider, ProviderAdapterContext context) {
            if (!BuiltInProviderTypes.contains(provider.type()) && !applicationHasItsOwnTypes) {
                return Optional.empty();
            }
            named.add(provider);
            return Optional.of(MockLlm.named(provider.name()));
        }
    }
}
