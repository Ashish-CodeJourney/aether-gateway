package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.domain.provider.ProviderProblem;
import com.aether.gateway.core.domain.provider.ProviderTypeSettings;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderProblemsUseCase;
import com.aether.gateway.core.port.RoutingReloadUseCase;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Hot-reloadable holder of the current routing policy and the
 * {@link ProviderAdapter} instances it wires up. gateway-router calls
 * {@link #reload()} in response to POST /admin/routes/reload; a fresh
 * read of the YAML file at {@code configPath} replaces the in-memory
 * policy atomically, with no restart.
 *
 * <p>The first load, when the process starts, does not
 * depend on DNS. A provider whose host does not resolve then is kept,
 * warned about and not called until its addresses have passed the
 * private-address check ({@link ProviderAddressGuard}). {@link #reload()}
 * is an operator's deliberate act and stays strict: a host that does not
 * resolve rejects it, so a typo is caught while someone is looking.
 *
 * <p>Takes an {@code adapterFactory} rather than constructing a concrete
 * {@code ProviderAdapter} implementation itself: gateway-router depends
 * only on the port, never on gateway-providers directly. The
 * factory is supplied by the wiring of gateway-proxy or the Spring Boot
 * starter - normally a {@link ProviderAdapterResolver} - the modules
 * allowed to know about concrete adapters (see
 * docs/design/module-boundaries.md).
 */
public class RoutingPolicyRepository implements RoutingSource, RoutingReloadUseCase, ProviderProblemsUseCase {

    private static final Set<String> NETWORKLESS_OR_LOCAL_TEST_TYPES = Set.of("mock", "echo");

    private final Path configPath;
    private final Function<ProviderConfig, ProviderAdapter> adapterFactory;
    private final RoutingYamlParser parser = new RoutingYamlParser();
    private final ProviderBaseUrlValidator baseUrlValidator;
    private final RoutingLoadOptions options;
    private final AtomicReference<LoadedRoutingConfig> config = new AtomicReference<>();
    private final RoutingPlaceholders placeholders;
    private final AtomicReference<Map<String, ProviderAdapter>> adapters = new AtomicReference<>(Map.of());
    private final AtomicReference<List<Supplier<Optional<ProviderProblem>>>> addressProblems = new AtomicReference<>(List.of());

    public RoutingPolicyRepository(Path configPath, Function<ProviderConfig, ProviderAdapter> adapterFactory) {
        this(configPath, adapterFactory, AllowedProviderHosts.NONE);
    }

    /**
     * {@code allowedProviderHosts} is fixed for the life of
     * the process on purpose - it comes from the operator's deployment
     * configuration, not from the routing file a reload re-reads, so a
     * change to routing.yaml can never widen its own allow-list.
     */
    public RoutingPolicyRepository(Path configPath, Function<ProviderConfig, ProviderAdapter> adapterFactory,
                                   AllowedProviderHosts allowedProviderHosts) {
        this(configPath, adapterFactory, RoutingLoadOptions.defaults().allowing(allowedProviderHosts));
    }

    public RoutingPolicyRepository(Path configPath, Function<ProviderConfig, ProviderAdapter> adapterFactory,
                                   RoutingLoadOptions options) {
        this.configPath = configPath;
        this.adapterFactory = adapterFactory;
        this.options = options;
        this.baseUrlValidator = options.baseUrlValidator();
        this.placeholders = options.placeholders();
        load(true);
    }

    /** Re-reads the routing file. Strict: a provider host that does not resolve rejects the reload. */
    public synchronized void reload() {
        load(false);
    }

    private synchronized void load(boolean startingUp) {
        try {
            String yaml = Files.readString(configPath);
            LoadedRoutingConfig loaded = parser.parse(yaml, placeholders);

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
            //
            // Issue #199: a host that does not resolve is a different
            // matter from one that resolves somewhere forbidden. On the
            // first load it is kept behind a guard that lets nothing
            // through until the check has been made; on a reload it is
            // still a rejected configuration.
            Map<String, ProviderAddressGuard> guards = new HashMap<>();
            List<String> unresolved = new ArrayList<>();
            for (ProviderConfig providerConfig : loaded.providers().values()) {
                if (hasAnAddressToValidate(providerConfig)) {
                    guards.put(providerConfig.name(), guardFor(providerConfig, startingUp, unresolved));
                }
            }

            // Issue #198: checked before any adapter is built, so with
            // fail-on-missing-credentials a provider with none rejects
            // the load as a whole.
            Map<String, String> missingCredentials = missingCredentials(loaded);
            if (options.failOnMissingCredentials() && !missingCredentials.isEmpty()) {
                throw new MissingProviderCredentialsException(missingCredentials);
            }

            // Issue #170: adapters are built before anything is
            // committed, so a provider no factory can build (an unknown
            // type, say) rejects the reload as a whole, like a rejected
            // base URL does.
            Map<String, ProviderAdapter> newAdapters = new HashMap<>();
            List<DeferredProviderAdapter> deferred = new ArrayList<>();
            for (ProviderConfig providerConfig : loaded.providers().values()) {
                ProviderAdapter adapter = build(providerConfig, startingUp, unresolved, deferred);
                ProviderAddressGuard guard = guards.get(providerConfig.name());
                newAdapters.put(providerConfig.name(), guard == null ? adapter : new AddressCheckedProviderAdapter(adapter, guard));
            }

            config.set(loaded);
            adapters.set(Map.copyOf(newAdapters));
            addressProblems.set(Stream.concat(
                    guards.values().stream().<Supplier<Optional<ProviderProblem>>>map(guard -> guard::problem),
                    deferred.stream().<Supplier<Optional<ProviderProblem>>>map(adapter -> adapter::problem)).toList());
            unresolved.forEach(reason -> options.warn(reason + ". The provider is kept but unverified: requests routed to it fail"
                    + " with provider_unreachable and move to the next provider in the chain until the host resolves and its"
                    + " addresses pass the private-address check."));
            missingCredentials.forEach((provider, reason) -> options.warn("Provider '" + provider + "' has no credentials: " + reason
                    + ". Requests routed to it are passed to the next provider in the chain with provider_credentials_missing."
                    + " Set " + RoutingLoadOptions.FAIL_ON_MISSING_CREDENTIALS_PROPERTY + "=true to refuse to start instead."));
            loaded.providers().values().forEach(this::warnIfCalledWithoutItsUsualKey);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load routing policy from " + configPath, e);
        }
    }

    // About an address the operator typed. At the default one, naming no
    // variable takes an apiKeyEnvVar written with no value.
    private void warnIfCalledWithoutItsUsualKey(ProviderConfig provider) {
        if (provider.apiKeyEnvVar() != null || provider.credentialsRef() != null) {
            return;
        }
        BuiltInProviderTypes.settingsOf(provider.type())
                .filter(settings -> settings.defaultBaseUrl().isPresent() && !settings.isDefaultAddress(provider.baseUrl()))
                .flatMap(ProviderTypeSettings::defaultApiKeyEnvVar)
                .ifPresent(variable -> options.warn("Provider '" + provider.name() + "' of type '" + provider.type()
                        + "' sets 'baseUrl' and names no apiKeyEnvVar or credentialsRef, so it is called without a key: "
                        + variable + " is used only with the default base URL. Name it with apiKeyEnvVar to send it,"
                        + " or ignore this for a server that needs no key."));
    }

    private ProviderAddressGuard guardFor(ProviderConfig provider, boolean startingUp, List<String> unresolved) {
        try {
            baseUrlValidator.validate(provider.name(), provider.baseUrl());
            return ProviderAddressGuard.verifiedAtLoad(provider.name(), provider.baseUrl(), baseUrlValidator, options.clock(), options::warn);
        } catch (UnresolvableProviderHostException e) {
            if (!startingUp) {
                throw e;
            }
            unresolved.add(e.getMessage());
            return ProviderAddressGuard.unverifiedAtLoad(provider.name(), provider.baseUrl(), baseUrlValidator, options.clock(),
                    options::warn, e.getMessage());
        }
    }

    // Issue #199: an adapter checks the hosts it will ask for tokens
    // while it is built (Azure, Vertex). One of those not resolving on
    // the first load defers the build instead of stopping the process.
    private ProviderAdapter build(ProviderConfig provider, boolean startingUp, List<String> unresolved,
                                  List<DeferredProviderAdapter> deferred) {
        try {
            return adapterFactory.apply(provider);
        } catch (UnresolvableProviderHostException e) {
            if (!startingUp) {
                throw e;
            }
            unresolved.add(e.getMessage());
            DeferredProviderAdapter later = new DeferredProviderAdapter(provider.name(), () -> adapterFactory.apply(provider),
                    options.clock(), options::warn, e.getMessage());
            deferred.add(later);
            return later;
        }
    }

    private Map<String, String> missingCredentials(LoadedRoutingConfig loaded) {
        Map<String, String> reasonByProvider = new LinkedHashMap<>();
        loaded.providers().values().forEach(provider ->
                options.missingCredentials(provider).ifPresent(reason -> reasonByProvider.put(provider.name(), reason)));
        return reasonByProvider;
    }

    /**
     * Asked afresh on every call, so a stored credential
     * created or deleted since the last load shows up without a reload.
     * The address problems come from the guards' short
     * cache, so asking also moves an unverified provider along when its
     * host has started to resolve.
     */
    @Override
    public List<ProviderProblem> providerProblems() {
        Stream<ProviderProblem> credentials = missingCredentials(config.get()).entrySet().stream()
                .map(missing -> new ProviderProblem(missing.getKey(), ProviderProblem.Kind.CREDENTIALS_MISSING, missing.getValue()));
        Stream<ProviderProblem> addresses = addressProblems.get().stream().map(Supplier::get).flatMap(Optional::stream);
        return Stream.concat(credentials, addresses).toList();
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
