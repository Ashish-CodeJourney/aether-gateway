package com.aether.gateway.core.domain;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Registered through {@code META-INF/services} for this module's tests:
 * records every host name the JVM is asked to resolve, then delegates to
 * the built-in resolver, so a test can assert that no lookup happened.
 */
public class RecordingResolverProvider extends InetAddressResolverProvider {

    private static final Set<String> LOOKED_UP_HOSTS = ConcurrentHashMap.newKeySet();

    public static Set<String> lookedUpHosts() {
        return Set.copyOf(LOOKED_UP_HOSTS);
    }

    @Override
    public InetAddressResolver get(Configuration configuration) {
        InetAddressResolver builtIn = configuration.builtinResolver();
        return new InetAddressResolver() {

            @Override
            public Stream<InetAddress> lookupByName(String host, LookupPolicy lookupPolicy) throws UnknownHostException {
                LOOKED_UP_HOSTS.add(host);
                return builtIn.lookupByName(host, lookupPolicy);
            }

            @Override
            public String lookupByAddress(byte[] address) throws UnknownHostException {
                return builtIn.lookupByAddress(address);
            }
        };
    }

    @Override
    public String name() {
        return "recording";
    }
}
