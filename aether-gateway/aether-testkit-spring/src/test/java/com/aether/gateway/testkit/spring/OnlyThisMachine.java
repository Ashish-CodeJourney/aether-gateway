package com.aether.gateway.testkit.spring;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Stream;

/**
 * No test of this module may call a real provider, not even with a made-up
 * key. This is the name service of the JVM the tests run in: it knows this
 * machine and nothing else, and a test that asks for another host fails.
 * It does not see an address written as a number, nor a lookup by Netty,
 * which has a DNS client of its own.
 */
public final class OnlyThisMachine extends InetAddressResolverProvider {

    /** Never resolved anywhere, so a routing file of these tests may name such a host. */
    private static final String NO_SUCH_HOST = ".invalid";
    private static final Queue<String> LOOKED_UP = new ConcurrentLinkedQueue<>();

    @Override
    public String name() {
        return "only this machine";
    }

    @Override
    public InetAddressResolver get(Configuration configuration) {
        InetAddressResolver real = configuration.builtinResolver();
        return new InetAddressResolver() {
            @Override
            public Stream<InetAddress> lookupByName(String host, LookupPolicy policy) throws UnknownHostException {
                if (host.equals("localhost") || host.equals(configuration.lookupLocalHostName())) {
                    return real.lookupByName(host, policy);
                }
                if (!host.endsWith(NO_SUCH_HOST)) {
                    LOOKED_UP.add(host);
                }
                throw new UnknownHostException(host + " is not this machine, and tests call nothing else");
            }

            @Override
            public String lookupByAddress(byte[] address) throws UnknownHostException {
                return real.lookupByAddress(address);
            }
        };
    }

    static List<String> takeLookedUp() {
        List<String> hosts = List.copyOf(LOOKED_UP);
        LOOKED_UP.removeAll(hosts);
        return hosts;
    }

    public static final class FailsTheTest implements AfterEachCallback {
        @Override
        public void afterEach(ExtensionContext test) {
            List<String> hosts = takeLookedUp();
            if (!hosts.isEmpty()) {
                throw new AssertionError("This test, or one that ran beside it, tried to call " + hosts + ". Give it a ProviderOnASocket.");
            }
        }
    }
}
