package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.IpAllowlist;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/**
 * Issue #116: the address a request came from, for per-key IP allowlists
 * and the anonymous per-IP limit. {@code X-Forwarded-For} is honoured only
 * when the connection itself comes from a configured trusted proxy
 * ({@code aether.security.trusted-proxies}); the client is then the
 * rightmost hop that is not a trusted proxy, so a value the caller
 * prepended to the header is never believed.
 */
@Component
public class ClientIpResolver {

    public static final String UNKNOWN = "unknown";

    private final IpAllowlist trustedProxies;

    @Autowired
    public ClientIpResolver(@Value("${aether.security.trusted-proxies:}") String trustedProxies) {
        this(Arrays.asList(trustedProxies.split(",")));
    }

    public ClientIpResolver(List<String> trustedProxies) {
        this.trustedProxies = IpAllowlist.of(trustedProxies.stream().map(String::trim).filter(s -> !s.isEmpty()).toList());
    }

    public String resolve(ServerHttpRequest request) {
        var remoteAddress = request.getRemoteAddress();
        String peer = remoteAddress != null && remoteAddress.getAddress() != null
                ? remoteAddress.getAddress().getHostAddress() : UNKNOWN;
        return resolve(peer, String.join(",", request.getHeaders().getOrEmpty("X-Forwarded-For")));
    }

    String resolve(String peer, String forwardedFor) {
        if (!isTrusted(peer) || forwardedFor == null || forwardedFor.isBlank()) {
            return peer;
        }
        List<String> hops = Arrays.stream(forwardedFor.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        return hops.reversed().stream()
                .filter(hop -> !isTrusted(hop))
                .findFirst()
                .orElse(hops.isEmpty() ? peer : hops.getFirst());
    }

    private boolean isTrusted(String address) {
        return !trustedProxies.entries().isEmpty() && trustedProxies.permits(address);
    }
}
