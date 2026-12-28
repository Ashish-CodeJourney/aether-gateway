package com.aether.gateway.core.domain.timeout;

import java.time.Duration;

/**
 * How long a call to an upstream provider may take before it is given up
 * as {@code 504 provider_timeout}. No call is unbounded: a provider that
 * accepts a request and then says nothing is cut at these limits and the
 * request moves on to the next provider.
 *
 * <p>{@link #DEFAULTS} are deliberately generous. A call to a reasoning
 * model that is not streamed can rightly take minutes, and before these
 * limits existed nothing was cut at all, so the defaults only have to
 * stop a call that would otherwise hang for ever. Routes that serve fast
 * models set shorter limits of their own.
 *
 * @param batchTransfer one upload or download of a batch file; set for the whole gateway only
 */
public record UpstreamTimeouts(Duration connect, Duration response, Duration firstChunk, Duration streamIdle, Duration request,
                               Duration batchTransfer) {

    public static final UpstreamTimeouts DEFAULTS = new UpstreamTimeouts(
            Duration.ofSeconds(5), Duration.ofMinutes(5), Duration.ofMinutes(5), Duration.ofMinutes(2), Duration.ofMinutes(10),
            Duration.ofMinutes(30));

    public UpstreamTimeouts {
        UpstreamLimit.CONNECT.requireValid(connect);
        UpstreamLimit.RESPONSE.requireValid(response);
        UpstreamLimit.FIRST_CHUNK.requireValid(firstChunk);
        UpstreamLimit.STREAM_IDLE.requireValid(streamIdle);
        UpstreamLimit.REQUEST.requireValid(request);
        UpstreamLimit.BATCH_TRANSFER.requireValid(batchTransfer);
    }

    /** These limits on calls, with the default limit on batch transfers. */
    public UpstreamTimeouts(Duration connect, Duration response, Duration firstChunk, Duration streamIdle, Duration request) {
        this(connect, response, firstChunk, streamIdle, request, Duration.ofMinutes(30));
    }

    public Duration get(UpstreamLimit limit) {
        return switch (limit) {
            case CONNECT -> connect;
            case RESPONSE -> response;
            case FIRST_CHUNK -> firstChunk;
            case STREAM_IDLE -> streamIdle;
            case REQUEST -> request;
            case BATCH_TRANSFER -> batchTransfer;
        };
    }

    /** These limits with every limit the overrides name replaced. */
    public UpstreamTimeouts with(TimeoutOverrides overrides) {
        return new UpstreamTimeouts(
                overrides.get(UpstreamLimit.CONNECT).orElse(connect),
                overrides.get(UpstreamLimit.RESPONSE).orElse(response),
                overrides.get(UpstreamLimit.FIRST_CHUNK).orElse(firstChunk),
                overrides.get(UpstreamLimit.STREAM_IDLE).orElse(streamIdle),
                overrides.get(UpstreamLimit.REQUEST).orElse(request),
                overrides.get(UpstreamLimit.BATCH_TRANSFER).orElse(batchTransfer));
    }

    /** These limits with each one raised to the floor's value where that is longer; none is lowered. */
    public UpstreamTimeouts atLeast(TimeoutOverrides floor) {
        return new UpstreamTimeouts(
                longer(connect, floor, UpstreamLimit.CONNECT),
                longer(response, floor, UpstreamLimit.RESPONSE),
                longer(firstChunk, floor, UpstreamLimit.FIRST_CHUNK),
                longer(streamIdle, floor, UpstreamLimit.STREAM_IDLE),
                longer(request, floor, UpstreamLimit.REQUEST),
                longer(batchTransfer, floor, UpstreamLimit.BATCH_TRANSFER));
    }

    private static Duration longer(Duration own, TimeoutOverrides floor, UpstreamLimit limit) {
        return floor.get(limit).filter(value -> value.compareTo(own) > 0).orElse(own);
    }
}
