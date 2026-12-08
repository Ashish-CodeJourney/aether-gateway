package com.aether.gateway.core.domain;

import java.net.Inet6Address;
import java.net.InetAddress;

/**
 * F9.3: pure classification of whether a resolved address falls inside
 * a private/reserved range - RFC 1918 (10/8, 172.16/12, 192.168/16),
 * loopback (127/8, ::1), link-local (169.254/16, fe80::/10), the IPv6
 * unique-local range (fc00::/7, which holds the AWS IPv6 metadata
 * endpoints fd00:ec2::254 and fd00:ec2::23), and the unspecified/any
 * address. Given an already-resolved address only (no DNS lookup here,
 * no I/O at all) - the caller (gateway-router's provider base URL
 * validation, since resolving a hostname is genuinely impure) owns
 * turning a configured hostname into the {@link InetAddress} this
 * checks.
 */
public final class PrivateNetworkAddresses {

    private PrivateNetworkAddresses() {
    }

    public static boolean isPrivateOrReserved(InetAddress address) {
        return address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || isUniqueLocalIpv6(address);
    }

    private static boolean isUniqueLocalIpv6(InetAddress address) {
        return address instanceof Inet6Address && (address.getAddress()[0] & 0xFE) == 0xFC;
    }
}
