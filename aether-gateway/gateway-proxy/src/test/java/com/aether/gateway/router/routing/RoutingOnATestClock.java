package com.aether.gateway.router.routing;

import java.net.InetAddress;
import java.time.InstantSource;

/** The loading options only this package may set: a clock of the test's own, and a resolver that finds every host. */
public final class RoutingOnATestClock {

    private RoutingOnATestClock() {
    }

    public static RoutingLoadOptions options(InstantSource clock) {
        return RoutingLoadOptions.defaults().reportingWarningsTo(warning -> { }).tellingTimeWith(clock)
                .resolvingHostsWith(host -> new InetAddress[] {InetAddress.getByName("93.184.216.34")});
    }

    /** As a provider's factory fails when a token host does not resolve while the routing file is loaded. */
    public static RuntimeException tokenHostNotResolved() {
        return new UnresolvableProviderHostException("token host could not be resolved", new java.net.UnknownHostException("login"));
    }
}
