package com.aether.gateway.core.domain;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.Arrays;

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

    private static final byte[] AWS_IPV6_INSTANCE_METADATA = awsIpv6Service(0x02, 0x54);
    private static final byte[] AWS_IPV6_CONTAINER_CREDENTIALS = awsIpv6Service(0x00, 0x23);

    private PrivateNetworkAddresses() {
    }

    private static byte[] awsIpv6Service(int secondLastByte, int lastByte) {
        byte[] address = new byte[16];
        address[0] = (byte) 0xfd;
        address[2] = (byte) 0x0e;
        address[3] = (byte) 0xc2;
        address[14] = (byte) secondLastByte;
        address[15] = (byte) lastByte;
        return address;
    }

    public static boolean isPrivateOrReserved(InetAddress address) {
        return address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || isUniqueLocalIpv6(address);
    }

    /**
     * Issue #166, ADR-032: the private addresses no operator allow-list
     * may open. Link-local (169.254.0.0/16, fe80::/10) is where every
     * cloud's instance metadata and credential service lives and never
     * where a model server does; the two AWS IPv6 metadata addresses sit
     * in the unique-local range, so they are named individually.
     */
    public static boolean isLinkLocalOrCloudMetadata(InetAddress address) {
        return address.isLinkLocalAddress() || isAwsIpv6Metadata(address.getAddress());
    }

    private static boolean isAwsIpv6Metadata(byte[] address) {
        return Arrays.equals(address, AWS_IPV6_INSTANCE_METADATA) || Arrays.equals(address, AWS_IPV6_CONTAINER_CREDENTIALS);
    }

    private static boolean isUniqueLocalIpv6(InetAddress address) {
        return address instanceof Inet6Address && (address.getAddress()[0] & 0xFE) == 0xFC;
    }
}
