package com.aether.gateway.core.domain;

import java.math.BigInteger;
import java.net.InetAddress;
import java.util.List;
import java.util.Optional;

/**
 * Issue #116: the addresses a key may be used from, as single IPv4/IPv6
 * addresses or CIDR blocks. An empty list allows every address. Only
 * literal addresses are accepted - a host name is never resolved.
 */
public record IpAllowlist(List<String> entries) {

    public static final IpAllowlist NONE = new IpAllowlist(List.of());

    private record Block(byte[] network, int prefixLength) {

        boolean contains(byte[] address) {
            if (address.length != network.length) {
                return false;
            }
            int bits = network.length * 8;
            BigInteger mask = BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.ONE)
                    .shiftRight(prefixLength).not();
            return new BigInteger(1, address).and(mask).equals(new BigInteger(1, network).and(mask));
        }
    }

    public IpAllowlist {
        entries = entries == null ? List.of() : entries.stream().map(String::trim).toList();
        entries.forEach(IpAllowlist::block);
    }

    public static IpAllowlist of(List<String> entries) {
        return new IpAllowlist(entries);
    }

    public boolean permits(String clientIp) {
        if (entries.isEmpty()) {
            return true;
        }
        return literal(clientIp)
                .map(address -> entries.stream().map(IpAllowlist::block).anyMatch(block -> block.contains(address)))
                .orElse(false);
    }

    private static Block block(String entry) {
        int slash = entry.indexOf('/');
        String addressPart = slash < 0 ? entry : entry.substring(0, slash);
        byte[] network = literal(addressPart)
                .orElseThrow(() -> new IllegalArgumentException("not an IP address or CIDR block: " + entry));
        int maxPrefix = network.length * 8;
        int prefix = slash < 0 ? maxPrefix : prefixLength(entry, entry.substring(slash + 1));
        if (prefix < 0 || prefix > maxPrefix) {
            throw new IllegalArgumentException("CIDR prefix out of range: " + entry);
        }
        return new Block(network, prefix);
    }

    private static int prefixLength(String entry, String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not an IP address or CIDR block: " + entry, e);
        }
    }

    private static Optional<byte[]> literal(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(InetAddress.ofLiteral(text.trim()).getAddress());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
