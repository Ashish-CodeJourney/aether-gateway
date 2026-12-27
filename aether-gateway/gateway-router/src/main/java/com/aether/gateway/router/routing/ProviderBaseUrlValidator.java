package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.PrivateNetworkAddresses;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/**
 * Rejects a provider base URL whose host resolves to a private or
 * reserved address, before {@link RoutingPolicyRepository} ever commits
 * it into the live routing table, so no request is ever dispatched to
 * that address. DNS resolution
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
 * <p>An operator can exempt named hosts and address
 * ranges with {@link AllowedProviderHosts}. Only provider base URLs get
 * that list; the no-argument validator used for token endpoints, MCP
 * servers and alert webhooks stays as strict as before. Link-local and
 * cloud metadata addresses are refused whatever the list says.
 */
public class ProviderBaseUrlValidator {

    interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private static final String SELF_HOSTED_GUIDE =
            "https://ashish-codejourney.github.io/aether-gateway/docs/guides/providers/#self-hosted-models-ollama-vllm-and-others";

    private static final String ALLOW_LIST_ADVICE = " by default; if this is a self-hosted provider you trust, list its host in "
            + AllowedProviderHosts.PROPERTY + " (" + AllowedProviderHosts.ENV_VAR + "). See " + SELF_HOSTED_GUIDE;

    private static final String NEVER_ALLOW_LISTABLE_ADVICE = "; link-local and cloud metadata addresses cannot be allow-listed in "
            + AllowedProviderHosts.PROPERTY;

    private final AllowedProviderHosts allowedHosts;
    private final HostResolver resolver;
    private final String rejectionAdvice;
    private final String neverAllowListableAdvice;

    public ProviderBaseUrlValidator() {
        this(AllowedProviderHosts.NONE, InetAddress::getAllByName, "", "");
    }

    public ProviderBaseUrlValidator(AllowedProviderHosts allowedHosts) {
        this(allowedHosts, InetAddress::getAllByName);
    }

    ProviderBaseUrlValidator(AllowedProviderHosts allowedHosts, HostResolver resolver) {
        this(allowedHosts, resolver, ALLOW_LIST_ADVICE, NEVER_ALLOW_LISTABLE_ADVICE);
    }

    private ProviderBaseUrlValidator(AllowedProviderHosts allowedHosts, HostResolver resolver, String rejectionAdvice,
                                     String neverAllowListableAdvice) {
        this.allowedHosts = allowedHosts;
        this.resolver = resolver;
        this.rejectionAdvice = rejectionAdvice;
        this.neverAllowListableAdvice = neverAllowListableAdvice;
    }

    public void validate(String providerName, String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new SsrfProtectionException("Provider '" + providerName + "' has no base URL");
        }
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
            rejectNeverAllowListable(providerName, resolvedIfKnown(host));
            return;
        }
        InetAddress[] resolved;
        try {
            resolved = resolver.resolve(host);
        } catch (UnknownHostException e) {
            throw new UnresolvableProviderHostException(
                    "Provider '" + providerName + "' base URL host could not be resolved: " + host, e);
        }
        rejectNeverAllowListable(providerName, resolved);
        for (InetAddress address : resolved) {
            if (PrivateNetworkAddresses.isPrivateOrReserved(address) && !allowedHosts.permits(address)) {
                throw new SsrfProtectionException(privateAddress(providerName, address) + rejectionAdvice);
            }
        }
    }

    /**
     * A trusted name is accepted without an address on purpose: the
     * gateway has to start before the Ollama container next to it has
     * one. When it does resolve, the answer is still checked for the
     * addresses nothing may open.
     */
    private InetAddress[] resolvedIfKnown(String trustedHost) {
        try {
            return resolver.resolve(trustedHost);
        } catch (UnknownHostException e) {
            return new InetAddress[0];
        }
    }

    private void rejectNeverAllowListable(String providerName, InetAddress[] resolved) {
        for (InetAddress address : resolved) {
            if (PrivateNetworkAddresses.isLinkLocalOrCloudMetadata(address)) {
                throw new SsrfProtectionException(privateAddress(providerName, address) + neverAllowListableAdvice);
            }
        }
    }

    private static String privateAddress(String providerName, InetAddress address) {
        return "Provider '" + providerName + "' base URL resolves to a private/reserved address ("
                + address.getHostAddress() + "), which is refused";
    }
}
