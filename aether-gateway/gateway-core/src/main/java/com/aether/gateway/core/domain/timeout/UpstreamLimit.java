package com.aether.gateway.core.domain.timeout;

import java.time.Duration;

/**
 * The limits on a call to an upstream provider. Each has one name, used
 * for the {@code timeouts:} block of a provider or route in routing.yaml
 * and, hyphenated, for the global {@code aether.routing.timeouts.*}
 * properties.
 */
public enum UpstreamLimit {

    /** Opening the connection to the provider. */
    CONNECT("connect"),
    /** A call that is not streamed: the whole answer, counted from the start of the attempt. */
    RESPONSE("response"),
    /** A streamed call: its first chunk, counted from the start of the attempt. */
    FIRST_CHUNK("firstChunk"),
    /** A streamed call: the longest silence between two chunks. */
    STREAM_IDLE("streamIdle"),
    /** One request across every attempt, retries and failovers included; for a stream, until its first chunk. */
    REQUEST("request"),
    /**
     * One upload or download of a batch file. A batch is not a request a
     * client waits on, and its files can be large, so it has a limit of
     * its own that is set for the whole gateway only.
     */
    BATCH_TRANSFER("batchTransfer");

    /** Longer than this is taken for a mistake in the unit, not a limit anyone means. */
    public static final Duration LONGEST = Duration.ofHours(1);

    private final String key;

    UpstreamLimit(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    Duration requireValid(Duration value) {
        if (value == null) {
            throw new IllegalArgumentException("timeouts." + key + " is missing");
        }
        if (value.isZero() || value.isNegative() || value.compareTo(LONGEST) > 0) {
            throw new IllegalArgumentException("timeouts." + key + " must be longer than zero and at most 1h, but is " + value);
        }
        return value;
    }
}
