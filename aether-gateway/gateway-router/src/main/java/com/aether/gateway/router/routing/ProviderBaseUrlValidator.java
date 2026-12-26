package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.PrivateNetworkAddresses;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/**
 * F9.3: rejects a provider base URL whose host resolves to a private or
 * reserved address, before {@link RoutingPolicyRepository} ever commits
 * it into the live routing table - "no request is ever dispatched to
 * that address" per this phase's own Cucumber scenario. DNS resolution
 * (the impure part) lives here, in gateway-router, next to the other
 * config-loading I/O {@link RoutingPolicyRepository} already does
 * directly; the actual private-range classification is the pure
 * {@link PrivateNetworkAddresses} predicate in gateway-core.
 *
 * <p>Resolves every address a hostname maps to (not just the first) and
 * rejects if *any* of them is private - a DNS record can return multiple
 * A/AAAA records, and an attacker only needs one of them to be internal
 * for SSRF to succeed.
 *
 * <p>Issue #166, ADR-032: an operator can exempt named hosts and address
 * ranges with {@link AllowedProviderHosts}. Only provider base URLs get
 * that list; the no-argument validator used for token endpoints, MCP
 * servers and alert webhooks stays as strict as before.
 */
public class ProviderBaseUrlValidator {

    interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private static final String ALLOW_LIST_ADVICE = "; if this is a self-hosted provider you trust, list its host in "
            + AllowedProviderHosts.PROPERTY + " (" + AllowedProviderHosts.ENV_VAR + ")";

    private final AllowedProviderHosts allowedHosts;
    private final HostResolver resolver;
    private final String rejectionAdvice;

    public ProviderBaseUrlValidator() {
        this(AllowedProviderHosts.NONE, InetAddress::getAllByName, "");
    }

    public ProviderBaseUrlValidator(AllowedProviderHosts allowedHosts) {
        this(allowedHosts, InetAddress::getAllByName);
    }

    ProviderBaseUrlValidator(AllowedProviderHosts allowedHosts, HostResolver resolver) {
        this(allowedHosts, resolver, ALLOW_LIST_ADVICE);
    }

    private ProviderBaseUrlValidator(AllowedProviderHosts allowedHosts, HostResolver resolver, String rejectionAdvice) {
        this.allowedHosts = allowedHosts;
        this.resolver = resolver;
        this.rejectionAdvice = rejectionAdvice;
    }

    public void validate(String providerName, String baseUrl) {
        String host;
        try {
            host = URI.create(baseUrl).getHost();
        } catch (IllegalArgumentException e) {
            throw new SsrfProtectionException(
                    "Provider '" + providerName + "' has an unparseable base URL: " + baseUrl, e);
        }
        if (host == null) {
            throw new SsrfProtectionException(
                    "Provider '" + providerName + "' has an unparseable base URL: " + baseUrl);
        }
        if (allowedHosts.trustsName(host)) {
            return;
        }
        InetAddress[] resolved;
        try {
            resolved = resolver.resolve(host);
        } catch (UnknownHostException e) {
            throw new SsrfProtectionException(
                    "Provider '" + providerName + "' base URL host could not be resolved: " + host, e);
        }
        for (InetAddress address : resolved) {
            if (PrivateNetworkAddresses.isPrivateOrReserved(address) && !allowedHosts.permits(address)) {
                throw new SsrfProtectionException(
                        "Provider '" + providerName + "' base URL resolves to a private/reserved address ("
                                + address.getHostAddress() + "), rejected per F9.3" + rejectionAdvice);
            }
        }
    }
}
