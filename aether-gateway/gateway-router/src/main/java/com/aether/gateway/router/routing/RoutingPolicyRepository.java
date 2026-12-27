package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.RoutingReloadUseCase;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * F2.7: hot-reloadable holder of the current routing policy and the
 * {@link ProviderAdapter} instances it wires up. gateway-router calls
 * {@link #reload()} in response to POST /admin/routes/reload; a fresh
 * read of the YAML file at {@code configPath} replaces the in-memory
 * policy atomically, with no restart.
 *
 * <p>Takes an {@code adapterFactory} rather than constructing a concrete
 * {@code ProviderAdapter} implementation itself: gateway-router depends
 * only on the port (ADR-001), never on gateway-providers directly. The
 * factory is supplied by the wiring of gateway-proxy or the Spring Boot
 * starter - normally a {@link ProviderAdapterResolver} - the modules
 * allowed to know about concrete adapters (see
 * docs/design/module-boundaries.md).
 */
public class RoutingPolicyRepository implements RoutingSource, RoutingReloadUseCase {

    private static final Set<String> NETWORKLESS_OR_LOCAL_TEST_TYPES = Set.of("mock", "echo");

    private final Path configPath;
    private final Function<ProviderConfig, ProviderAdapter> adapterFactory;
    private final RoutingYamlParser parser = new RoutingYamlParser();
    private final ProviderBaseUrlValidator baseUrlValidator;
    private final AtomicReference<LoadedRoutingConfig> config = new AtomicReference<>();
    private final AtomicReference<Map<String, ProviderAdapter>> adapters = new AtomicReference<>(Map.of());

    public RoutingPolicyRepository(Path configPath, Function<ProviderConfig, ProviderAdapter> adapterFactory) {
        this(configPath, adapterFactory, AllowedProviderHosts.NONE);
    }

    /**
     * Issue #166: {@code allowedProviderHosts} is fixed for the life of
     * the process on purpose - it comes from the operator's deployment
     * configuration, not from the routing file a reload re-reads, so a
     * change to routing.yaml can never widen its own allow-list.
     */
    public RoutingPolicyRepository(Path configPath, Function<ProviderConfig, ProviderAdapter> adapterFactory,
                                   AllowedProviderHosts allowedProviderHosts) {
        this.configPath = configPath;
        this.adapterFactory = adapterFactory;
        this.baseUrlValidator = new ProviderBaseUrlValidator(allowedProviderHosts);
        reload();
    }

    public synchronized void reload() {
        try {
            String yaml = Files.readString(configPath);
            LoadedRoutingConfig loaded = parser.parse(yaml);

            // F9.3: validated before anything below is committed - a
            // rejected provider means this whole reload is rejected and
            // the previous (already-validated) config keeps serving, so
            // "no request is ever dispatched to that address" holds even
            // for a reload that mixes one bad provider in with good ones.
            // Scoped to real, operator-configured provider types only
            // ("type" other than the "mock" default) - mock-primary/
            // mock-fallback deliberately point at localhost for every
            // dev/test/docker-compose/kind setup this project has, and
            // that is not the SSRF risk F9.3 exists for (an operator
            // pointing a *real* provider at their own internal network).
            // A self-hosted provider that is meant to be internal is
            // let through by the operator's allow-list (issue #166).
            // "echo" answers in-process and never opens a connection, so
            // it has no address to validate.
            for (ProviderConfig providerConfig : loaded.providers().values()) {
                if (hasAnAddressToValidate(providerConfig)) {
                    baseUrlValidator.validate(providerConfig.name(), providerConfig.baseUrl());
                }
            }

            // Issue #170: adapters are built before anything is
            // committed, so a provider no factory can build (an unknown
            // type, say) rejects the reload as a whole, like a rejected
            // base URL does.
            Map<String, ProviderAdapter> newAdapters = new HashMap<>();
            for (ProviderConfig providerConfig : loaded.providers().values()) {
                newAdapters.put(providerConfig.name(), adapterFactory.apply(providerConfig));
            }

            config.set(loaded);
            adapters.set(Map.copyOf(newAdapters));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load routing policy from " + configPath, e);
        }
    }

    // Issue #170: a provider of a custom type (one a registered
    // ProviderAdapterFactory builds) that names no base URL answers
    // in-process, so there is no address to check. A built-in network
    // type always needs one, and a custom type that does name one is
    // checked like any other.
    private static boolean hasAnAddressToValidate(ProviderConfig providerConfig) {
        if (NETWORKLESS_OR_LOCAL_TEST_TYPES.contains(providerConfig.type())) {
            return false;
        }
        return providerConfig.baseUrl() != null || BuiltInProviderTypes.contains(providerConfig.type());
    }

    public Optional<RouteConfig> routeFor(String alias) {
        return Optional.ofNullable(config.get().routes().get(alias));
    }

    public Optional<ProviderAdapter> adapterFor(String providerName) {
        return Optional.ofNullable(adapters.get().get(providerName));
    }

    public Map<String, RouteConfig> allRoutes() {
        return config.get().routes();
    }

    @Override
    public TimeoutOverrides timeoutsFor(String providerName) {
        ProviderConfig provider = config.get().providers().get(providerName);
        return provider == null ? TimeoutOverrides.NONE : provider.timeouts().own();
    }
}
