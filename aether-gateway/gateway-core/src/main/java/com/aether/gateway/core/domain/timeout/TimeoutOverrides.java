package com.aether.gateway.core.domain.timeout;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/**
 * Issue #193: the limits a provider or a route sets for itself in
 * routing.yaml. A limit it does not name is inherited.
 */
public record TimeoutOverrides(Map<UpstreamLimit, Duration> limits) {

    public static final TimeoutOverrides NONE = new TimeoutOverrides(Map.of());

    public TimeoutOverrides {
        limits.forEach(UpstreamLimit::requireValid);
        limits = Map.copyOf(limits);
    }

    public static TimeoutOverrides of(Map<UpstreamLimit, Duration> limits) {
        return limits.isEmpty() ? NONE : new TimeoutOverrides(limits);
    }

    public Optional<Duration> get(UpstreamLimit limit) {
        return Optional.ofNullable(limits.get(limit));
    }

    public boolean isEmpty() {
        return limits.isEmpty();
    }

    /** For each limit either side names, the longer of the two values. */
    public TimeoutOverrides longestOf(TimeoutOverrides other) {
        Map<UpstreamLimit, Duration> longest = new EnumMap<>(UpstreamLimit.class);
        longest.putAll(limits);
        other.limits.forEach((limit, value) -> longest.merge(limit, value, (mine, theirs) -> mine.compareTo(theirs) >= 0 ? mine : theirs));
        return of(longest);
    }
}
