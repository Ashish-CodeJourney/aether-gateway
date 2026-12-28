package com.aether.gateway.providers;

import java.util.regex.Matcher;

/**
 * The version in a model's name, as one number that can be compared: 405
 * for 4.5. A name of a known family without one, such as an alias for
 * the latest model, is {@link #NEWEST}: a parameter left out is reported,
 * one the newest model rejects fails the request.
 */
public final class ModelVersion {

    public static final int NEWEST = Integer.MAX_VALUE;

    private ModelVersion() {
    }

    /** The version in the first two groups of {@code match}, of which the second may be missing. */
    public static int of(Matcher match) {
        int minor = match.group(2) == null ? 0 : Integer.parseInt(match.group(2));
        return Integer.parseInt(match.group(1)) * 100 + minor;
    }
}
