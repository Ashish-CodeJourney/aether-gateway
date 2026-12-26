package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.IpAllowlist;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Issue #166, ADR-032: the provider hosts an operator has said may sit
 * on a private or reserved address (a local Ollama, vLLM on a cluster
 * service name), read from {@code aether.security.allowed-provider-hosts}.
 * Empty by default, which leaves F9.3's private-address check exactly
 * as strict as it was.
 *
 * <p>Two kinds of entry, deliberately different in what they vouch for.
 * A host name is trusted as a name: whatever it resolves to, the
 * operator has said that name is theirs. An IP address or CIDR range
 * vouches only for addresses inside it, so a host is accepted through
 * one only when every private address it resolves to is inside a listed
 * range.
 *
 * <p>Neither kind opens a link-local or cloud metadata address;
 * {@link ProviderBaseUrlValidator} refuses those before it consults
 * this list.
 */
public final class AllowedProviderHosts {

    public static final String PROPERTY = "aether.security.allowed-provider-hosts";
    public static final String ENV_VAR = "AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS";
    public static final AllowedProviderHosts NONE = new AllowedProviderHosts(Set.of(), IpAllowlist.NONE);

    // No underscore: java.net.URI reports no host for such a name, so the
    // entry could never match and the provider would stay rejected.
    private static final Pattern HOST_NAME = Pattern.compile("[a-z0-9]([a-z0-9.-]*[a-z0-9])?");
    private static final Pattern IPV4_SHAPED = Pattern.compile("[0-9.]+");
    private static final Pattern DOTTED_QUAD = Pattern.compile("[0-9]{1,3}(\\.[0-9]{1,3}){3}");

    private final Set<String> names;
    private final IpAllowlist ranges;

    private AllowedProviderHosts(Set<String> names, IpAllowlist ranges) {
        this.names = names;
        this.ranges = ranges;
    }

    public static AllowedProviderHosts parse(String commaSeparated) {
        return of(commaSeparated == null ? List.of() : Arrays.asList(commaSeparated.split(",")));
    }

    public static AllowedProviderHosts of(Collection<String> entries) {
        List<String> cleaned = entries.stream()
                .map(entry -> entry.trim().toLowerCase(Locale.ROOT))
                .filter(entry -> !entry.isEmpty())
                .toList();
        Set<String> names = cleaned.stream()
                .filter(entry -> !isAddressOrRange(entry))
                .map(AllowedProviderHosts::hostName)
                .collect(Collectors.toUnmodifiableSet());
        List<String> ranges = cleaned.stream()
                .filter(AllowedProviderHosts::isAddressOrRange)
                .map(AllowedProviderHosts::range)
                .toList();
        return new AllowedProviderHosts(names, IpAllowlist.of(ranges));
    }

    boolean trustsName(String host) {
        return host != null && names.contains(host.toLowerCase(Locale.ROOT));
    }

    boolean permits(InetAddress address) {
        // An empty IpAllowlist permits every address; an empty provider
        // allow-list must permit none.
        return !ranges.entries().isEmpty() && ranges.permits(address.getHostAddress());
    }

    private static boolean isAddressOrRange(String entry) {
        return entry.contains("/") || entry.contains(":") || IPV4_SHAPED.matcher(entry).matches();
    }

    private static String hostName(String entry) {
        if (!HOST_NAME.matcher(entry).matches()) {
            throw invalid(entry, null);
        }
        return entry;
    }

    private static String range(String entry) {
        String unbracketed = entry.replace("[", "").replace("]", "");
        String address = unbracketed.contains("/") ? unbracketed.substring(0, unbracketed.indexOf('/')) : unbracketed;
        // The JDK also reads "10.0" and "10" as IPv4 addresses, which
        // would turn a mistyped "10/8" into 0.0.0.10/8.
        if (!address.contains(":") && !DOTTED_QUAD.matcher(address).matches()) {
            throw invalid(entry, null);
        }
        try {
            IpAllowlist.of(List.of(unbracketed));
        } catch (IllegalArgumentException e) {
            throw invalid(entry, e);
        }
        return unbracketed;
    }

    private static IllegalArgumentException invalid(String entry, Exception cause) {
        return new IllegalArgumentException(PROPERTY + " (" + ENV_VAR + ") entry '" + entry
                + "' is not a host name, IP address or CIDR range; list hosts only, with no scheme, port or path", cause);
    }
}
