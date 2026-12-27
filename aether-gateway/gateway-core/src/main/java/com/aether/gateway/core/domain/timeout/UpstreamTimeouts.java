package com.aether.gateway.core.domain.timeout;

import java.time.Duration;

/**
 * Issue #193 (ADR-038): how long a call to an upstream provider may take
 * before it is given up as {@code 504 provider_timeout}. No call is
 * unbounded: a provider that accepts a request and then says nothing is
 * cut at these limits and the request moves on to the next provider.
 *
 * <p>{@link #DEFAULTS} are deliberately generous. A model that reasons
 * for a minute before its first token must not be cut off, and before
 * these limits existed nothing was, so the defaults only have to stop a
 * call that would otherwise hang for ever. Routes that serve fast models
 * set shorter limits of their own.
 */
public record UpstreamTimeouts(Duration connect, Duration response, Duration firstChunk, Duration streamIdle, Duration request) {

    public static final UpstreamTimeouts DEFAULTS = new UpstreamTimeouts(
            Duration.ofSeconds(5), Duration.ofMinutes(2), Duration.ofMinutes(2), Duration.ofMinutes(1), Duration.ofMinutes(5));

    public UpstreamTimeouts {
        UpstreamLimit.CONNECT.requireValid(connect);
        UpstreamLimit.RESPONSE.requireValid(response);
        UpstreamLimit.FIRST_CHUNK.requireValid(firstChunk);
        UpstreamLimit.STREAM_IDLE.requireValid(streamIdle);
        UpstreamLimit.REQUEST.requireValid(request);
    }

    public Duration get(UpstreamLimit limit) {
        return switch (limit) {
            case CONNECT -> connect;
            case RESPONSE -> response;
            case FIRST_CHUNK -> firstChunk;
            case STREAM_IDLE -> streamIdle;
            case REQUEST -> request;
        };
    }

    /** These limits with every limit the overrides name replaced. */
    public UpstreamTimeouts with(TimeoutOverrides overrides) {
        return new UpstreamTimeouts(
                overrides.get(UpstreamLimit.CONNECT).orElse(connect),
                overrides.get(UpstreamLimit.RESPONSE).orElse(response),
                overrides.get(UpstreamLimit.FIRST_CHUNK).orElse(firstChunk),
                overrides.get(UpstreamLimit.STREAM_IDLE).orElse(streamIdle),
                overrides.get(UpstreamLimit.REQUEST).orElse(request));
    }

    /** These limits with each one raised to the floor's value where that is longer; none is lowered. */
    public UpstreamTimeouts atLeast(TimeoutOverrides floor) {
        return new UpstreamTimeouts(
                longer(connect, floor, UpstreamLimit.CONNECT),
                longer(response, floor, UpstreamLimit.RESPONSE),
                longer(firstChunk, floor, UpstreamLimit.FIRST_CHUNK),
                longer(streamIdle, floor, UpstreamLimit.STREAM_IDLE),
                longer(request, floor, UpstreamLimit.REQUEST));
    }

    private static Duration longer(Duration own, TimeoutOverrides floor, UpstreamLimit limit) {
        return floor.get(limit).filter(value -> value.compareTo(own) > 0).orElse(own);
    }
}
