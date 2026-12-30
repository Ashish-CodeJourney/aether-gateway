package com.aether.gateway.router.routing;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.InstantSource;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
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
    private final Function<String, Optional<String>> placeholderLookup;
    private final Set<String> allowedPlaceholders;

    private RoutingLoadOptions(AllowedProviderHosts allowedProviderHosts, Function<ProviderConfig, Optional<String>> missingCredentials,
                               boolean failOnMissingCredentials, Consumer<String> warnings,
                               ProviderBaseUrlValidator.HostResolver hostResolver, InstantSource clock,
                               Function<String, Optional<String>> placeholderLookup, Set<String> allowedPlaceholders) {
        this.allowedProviderHosts = allowedProviderHosts;
        this.missingCredentials = missingCredentials;
        this.failOnMissingCredentials = failOnMissingCredentials;
        this.warnings = warnings;
        this.hostResolver = hostResolver;
        this.clock = clock;
        this.placeholderLookup = placeholderLookup;
        this.allowedPlaceholders = allowedPlaceholders;
    }

    /** No allow-listed hosts, no credential check, warnings to the JDK system logger. */
    public static RoutingLoadOptions defaults() {
        return new RoutingLoadOptions(AllowedProviderHosts.NONE, provider -> Optional.empty(), false,
                warning -> LOG.log(System.Logger.Level.WARNING, warning), InetAddress::getAllByName, InstantSource.system(), null, Set.of());
    }

    public RoutingLoadOptions allowing(AllowedProviderHosts hosts) {
        return new RoutingLoadOptions(hosts, missingCredentials, failOnMissingCredentials, warnings, hostResolver, clock, placeholderLookup, allowedPlaceholders);
    }

    /**
     * {@code check} answers why a provider has no credentials,
     * or empty; normally {@link ProviderAdapterResolver#missingCredentials}.
     */
    public RoutingLoadOptions checkingCredentialsWith(Function<ProviderConfig, Optional<String>> check) {
        return new RoutingLoadOptions(allowedProviderHosts, check, failOnMissingCredentials, warnings, hostResolver, clock, placeholderLookup, allowedPlaceholders);
    }

    /** Refuse a load or reload that names a provider with no credentials, instead of warning about it. */
    public RoutingLoadOptions failingOnMissingCredentials(boolean fail) {
        return new RoutingLoadOptions(allowedProviderHosts, missingCredentials, fail, warnings, hostResolver, clock, placeholderLookup, allowedPlaceholders);
    }

    public RoutingLoadOptions reportingWarningsTo(Consumer<String> sink) {
        return new RoutingLoadOptions(allowedProviderHosts, missingCredentials, failOnMissingCredentials, sink, hostResolver, clock, placeholderLookup, allowedPlaceholders);
    }

    /**
     * Resolves {@code ${NAME}} and
     * {@code ${NAME:default}} in the text settings of the routing file
     * with {@code lookup} (empty for a variable that is not set). Without
     * this a placeholder in the file is a configuration error. Whatever
     * the lookup knows, a variable that holds or is named like a
     * credential is never expanded.
     */
    public RoutingLoadOptions resolvingPlaceholdersWith(Function<String, Optional<String>> lookup) {
        return new RoutingLoadOptions(allowedProviderHosts, missingCredentials, failOnMissingCredentials, warnings, hostResolver, clock,
                lookup, allowedPlaceholders);
    }

    /**
     * When {@code names} is not empty, the only variables a
     * placeholder in the routing file may use
     * ({@code aether.security.allowed-routing-placeholders}).
     */
    public RoutingLoadOptions allowingOnlyPlaceholders(Collection<String> names) {
        return new RoutingLoadOptions(allowedProviderHosts, missingCredentials, failOnMissingCredentials, warnings, hostResolver, clock,
                placeholderLookup, Set.copyOf(names));
    }

    /**
     * For an application's tests, whose providers are stand-ins that are
     * never called over the network: loads the file without asking DNS
     * for any host, taking every name for a public one. An address
     * written as a number is still checked. Never use it where providers
     * are called: it switches off the check that a host name does not
     * lead to a private address.
     */
    public RoutingLoadOptions withoutResolvingHosts() {
        return resolvingHostsWith(RoutingLoadOptions::withoutDns);
    }

    private static InetAddress[] withoutDns(String host) throws UnknownHostException {
        boolean writtenAsANumber = host.contains(":") || host.chars().allMatch(character -> character == '.' || Character.isDigit(character));
        return writtenAsANumber
                ? InetAddress.getAllByName(host)
                : new InetAddress[] {InetAddress.getByAddress(host, new byte[] {1, 1, 1, 1})};
    }

    /** For tests: the lookups the address check makes, in place of the JDK's. */
    RoutingLoadOptions resolvingHostsWith(ProviderBaseUrlValidator.HostResolver resolver) {
        return new RoutingLoadOptions(allowedProviderHosts, missingCredentials, failOnMissingCredentials, warnings, resolver, clock,
                placeholderLookup, allowedPlaceholders);
    }

    /** For tests: the clock the address check's short cache runs on. */
    RoutingLoadOptions tellingTimeWith(InstantSource time) {
        return new RoutingLoadOptions(allowedProviderHosts, missingCredentials, failOnMissingCredentials, warnings, hostResolver, time,
                placeholderLookup, allowedPlaceholders);
    }

    ProviderBaseUrlValidator baseUrlValidator() {
        return new ProviderBaseUrlValidator(allowedProviderHosts, hostResolver);
    }

    InstantSource clock() {
        return clock;
    }

    // One per repository: it remembers the credential variables of every
    // file that repository has loaded.
    RoutingPlaceholders placeholders() {
        return placeholderLookup == null
                ? RoutingPlaceholders.refusingAll()
                : RoutingPlaceholders.resolvingWith(placeholderLookup, allowedPlaceholders);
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
