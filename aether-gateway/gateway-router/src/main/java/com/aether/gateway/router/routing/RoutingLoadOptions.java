package com.aether.gateway.router.routing;

import java.net.InetAddress;
import java.time.InstantSource;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * What {@link RoutingPolicyRepository} is told once, by the wiring of
 * the gateway or the Spring Boot starter, about how to load routing
 * files. All of it comes from the operator's deployment configuration
 * and none from the routing file, so a reload cannot change it.
 */
public final class RoutingLoadOptions {

    public static final String FAIL_ON_MISSING_CREDENTIALS_PROPERTY = "aether.routing.fail-on-missing-credentials";

    private static final System.Logger LOG = System.getLogger(RoutingPolicyRepository.class.getName());

    private final AllowedProviderHosts allowedProviderHosts;
    private final Function<ProviderConfig, Optional<String>> missingCredentials;
    private final boolean failOnMissingCredentials;
    private final Consumer<String> warnings;
    private final ProviderBaseUrlValidator.HostResolver hostResolver;
    private final InstantSource clock;

    private RoutingLoadOptions(AllowedProviderHosts allowedProviderHosts, Function<ProviderConfig, Optional<String>> missingCredentials,
                               boolean failOnMissingCredentials, Consumer<String> warnings,
                               ProviderBaseUrlValidator.HostResolver hostResolver, InstantSource clock) {
        this.allowedProviderHosts = allowedProviderHosts;
        this.missingCredentials = missingCredentials;
        this.failOnMissingCredentials = failOnMissingCredentials;
        this.warnings = warnings;
        this.hostResolver = hostResolver;
        this.clock = clock;
    }

    /** No allow-listed hosts, no credential check, warnings to the JDK system logger. */
    public static RoutingLoadOptions defaults() {
        return new RoutingLoadOptions(AllowedProviderHosts.NONE, provider -> Optional.empty(), false,
                warning -> LOG.log(System.Logger.Level.WARNING, warning), InetAddress::getAllByName, InstantSource.system());
    }

    public RoutingLoadOptions allowing(AllowedProviderHosts hosts) {
        return new RoutingLoadOptions(hosts, missingCredentials, failOnMissingCredentials, warnings, hostResolver, clock);
    }

    /**
     * Issue #198: {@code check} answers why a provider has no credentials,
     * or empty; normally {@link ProviderAdapterResolver#missingCredentials}.
     */
    public RoutingLoadOptions checkingCredentialsWith(Function<ProviderConfig, Optional<String>> check) {
        return new RoutingLoadOptions(allowedProviderHosts, check, failOnMissingCredentials, warnings, hostResolver, clock);
    }

    /** Issue #198: refuse a load or reload that names a provider with no credentials, instead of warning about it. */
    public RoutingLoadOptions failingOnMissingCredentials(boolean fail) {
        return new RoutingLoadOptions(allowedProviderHosts, missingCredentials, fail, warnings, hostResolver, clock);
    }

    public RoutingLoadOptions reportingWarningsTo(Consumer<String> sink) {
        return new RoutingLoadOptions(allowedProviderHosts, missingCredentials, failOnMissingCredentials, sink, hostResolver, clock);
    }

    /** For tests: the lookups the address check makes, in place of the JDK's. */
    RoutingLoadOptions resolvingHostsWith(ProviderBaseUrlValidator.HostResolver resolver) {
        return new RoutingLoadOptions(allowedProviderHosts, missingCredentials, failOnMissingCredentials, warnings, resolver, clock);
    }

    /** For tests: the clock the address check's short cache runs on. */
    RoutingLoadOptions tellingTimeWith(InstantSource time) {
        return new RoutingLoadOptions(allowedProviderHosts, missingCredentials, failOnMissingCredentials, warnings, hostResolver, time);
    }

    ProviderBaseUrlValidator baseUrlValidator() {
        return new ProviderBaseUrlValidator(allowedProviderHosts, hostResolver);
    }

    InstantSource clock() {
        return clock;
    }

    Optional<String> missingCredentials(ProviderConfig provider) {
        return missingCredentials.apply(provider);
    }

    boolean failOnMissingCredentials() {
        return failOnMissingCredentials;
    }

    void warn(String warning) {
        warnings.accept(warning);
    }
}
