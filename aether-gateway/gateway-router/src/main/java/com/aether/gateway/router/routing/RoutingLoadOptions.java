package com.aether.gateway.router.routing;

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

    private RoutingLoadOptions(AllowedProviderHosts allowedProviderHosts, Function<ProviderConfig, Optional<String>> missingCredentials,
                               boolean failOnMissingCredentials, Consumer<String> warnings) {
        this.allowedProviderHosts = allowedProviderHosts;
        this.missingCredentials = missingCredentials;
        this.failOnMissingCredentials = failOnMissingCredentials;
        this.warnings = warnings;
    }

    /** No allow-listed hosts, no credential check, warnings to the JDK system logger. */
    public static RoutingLoadOptions defaults() {
        return new RoutingLoadOptions(AllowedProviderHosts.NONE, provider -> Optional.empty(), false,
                warning -> LOG.log(System.Logger.Level.WARNING, warning));
    }

    public RoutingLoadOptions allowing(AllowedProviderHosts hosts) {
        return new RoutingLoadOptions(hosts, missingCredentials, failOnMissingCredentials, warnings);
    }

    /**
     * Issue #198: {@code check} answers why a provider has no credentials,
     * or empty; normally {@link ProviderAdapterResolver#missingCredentials}.
     */
    public RoutingLoadOptions checkingCredentialsWith(Function<ProviderConfig, Optional<String>> check) {
        return new RoutingLoadOptions(allowedProviderHosts, check, failOnMissingCredentials, warnings);
    }

    /** Issue #198: refuse a load or reload that names a provider with no credentials, instead of warning about it. */
    public RoutingLoadOptions failingOnMissingCredentials(boolean fail) {
        return new RoutingLoadOptions(allowedProviderHosts, missingCredentials, fail, warnings);
    }

    public RoutingLoadOptions reportingWarningsTo(Consumer<String> sink) {
        return new RoutingLoadOptions(allowedProviderHosts, missingCredentials, failOnMissingCredentials, sink);
    }

    AllowedProviderHosts allowedProviderHosts() {
        return allowedProviderHosts;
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
