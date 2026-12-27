package com.aether.gateway.testkit.cassette;

/**
 * What a replayed stream fails with when the recorded stream failed with
 * an exception that was not a provider error. The original exception's
 * class may not exist on the test classpath, so it is kept by name. The
 * router treats it as it treated the original: it is not a
 * {@code ProviderStreamException}, so it ends the stream without failover.
 */
public final class ReplayedStreamException extends RuntimeException {

    private final String originalType;

    public ReplayedStreamException(String originalType, String message) {
        super(message);
        this.originalType = originalType;
    }

    /** The class name of the exception that ended the stream when it was recorded. */
    public String originalType() {
        return originalType;
    }
}
