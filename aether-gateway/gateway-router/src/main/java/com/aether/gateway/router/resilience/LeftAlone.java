package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.RoutingSource;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/**
 * The providers that asked not to be called for a while, kept by
 * provider and model as circuit breakers are. Until that time has passed
 * other requests prefer another provider, instead of finding out one by
 * one that this one still refuses. It is not a circuit breaker: one
 * answer is enough, the provider says for how long, nothing is measured
 * or probed, and a request that no other provider can serve calls it all
 * the same.
 *
 * <p>A provider is left alone for a limited time only, but what it asked
 * for is remembered in full, because that is what a caller nobody could
 * serve is told. The last thing it asked for counts, also when that is
 * a shorter wait than before, and also when the request that heard it
 * first gets to say so last; a failure without a wait changes nothing.
 *
 * <p>A caller that brings its own key to a provider has that key's
 * limits, not the gateway's: what a provider says to one is not held
 * against the other.
 */
final class LeftAlone {

    private record Asked(long atNanos, long leftAloneUntilNanos, long readyAtNanos) {
    }

    private final LongSupplier nanoClock;
    private final Duration atMost;
    private final ConcurrentMap<String, Asked> asked = new ConcurrentHashMap<>();

    LeftAlone(LongSupplier nanoClock, Duration atMost) {
        this.nanoClock = nanoClock;
        this.atMost = atMost;
    }

    /**
     * What one request sees. Whose key it uses at each provider is looked
     * up here, once, because the lookup may read a database and the
     * request may later be on a thread that must not block.
     */
    ForOneRequest forRequest(List<ChainMember> chain, RoutingSource routing, String apiKeyId) {
        if (apiKeyId == null || atMost.isZero()) {
            return new ForOneRequest(Set.of());
        }
        return new ForOneRequest(chain.stream()
                .map(ChainMember::provider)
                .distinct()
                .filter(provider -> routing.adapterFor(provider).filter(adapter -> mayUseKeyOfCaller(adapter, apiKeyId)).isPresent())
                .collect(Collectors.toUnmodifiableSet()));
    }

    /** A failed lookup is no reason to refuse the request; the provider is then called as if nobody had asked for a wait. */
    private static boolean mayUseKeyOfCaller(ProviderAdapter adapter, String apiKeyId) {
        try {
            return adapter.usesKeyOfCaller(apiKeyId);
        } catch (RuntimeException unknown) {
            return true;
        }
    }

    final class ForOneRequest {

        private final Set<String> providersCalledWithKeyOfCaller;

        private ForOneRequest(Set<String> providersCalledWithKeyOfCaller) {
            this.providersCalledWithKeyOfCaller = providersCalledWithKeyOfCaller;
        }

        void askedToWait(ChainMember member, Optional<Duration> retryAfter) {
            if (retryAfter.isEmpty() || atMost.isZero() || providersCalledWithKeyOfCaller.contains(member.provider())) {
                return;
            }
            Duration wait = retryAfter.get();
            long now = nanoClock.getAsLong();
            long leftAloneFor = (wait.compareTo(atMost) < 0 ? wait : atMost).toNanos();
            Asked latest = new Asked(now, now + leftAloneFor, now + wait.toNanos());
            asked.compute(keyOf(member), (key, before) -> before != null && before.atNanos() - now > 0 ? before : latest);
        }

        /** While the provider is to be left alone: what is left of the wait it asked for. Empty when it may be called. */
        Optional<Duration> timeLeft(ChainMember member) {
            Asked before = asked.get(keyOf(member));
            if (before == null) {
                return Optional.empty();
            }
            long now = nanoClock.getAsLong();
            if (before.leftAloneUntilNanos() - now <= 0) {
                asked.remove(keyOf(member), before);
                return Optional.empty();
            }
            return providersCalledWithKeyOfCaller.contains(member.provider())
                    ? Optional.empty()
                    : Optional.of(Duration.ofNanos(before.readyAtNanos() - now));
        }
    }

    /** Every provider may be called again, whatever it asked for. */
    void forget() {
        asked.clear();
    }

    /** This provider may be called again with every model. */
    void forget(String provider) {
        asked.keySet().removeIf(key -> key.startsWith(provider + ":"));
    }

    private static String keyOf(ChainMember member) {
        return member.provider() + ":" + member.model();
    }
}
