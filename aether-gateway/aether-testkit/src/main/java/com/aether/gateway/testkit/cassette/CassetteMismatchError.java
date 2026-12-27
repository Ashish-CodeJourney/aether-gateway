package com.aether.gateway.testkit.cassette;

/**
 * Thrown in replay when a request matches no unused recording. It is an
 * {@link AssertionError}, so it fails the test instead of being handled
 * as a provider failure, and its message names the closest recording and
 * the fields in which the request differs from it. A mismatch is never
 * answered with another recording.
 */
public final class CassetteMismatchError extends AssertionError {

    private final String cassette;
    private final String provider;

    CassetteMismatchError(String message, String cassette, String provider) {
        super(message);
        this.cassette = cassette;
        this.provider = provider;
    }

    /** The name of the cassette that was being replayed. */
    public String cassette() {
        return cassette;
    }

    /** The provider the unmatched request was sent to. */
    public String provider() {
        return provider;
    }
}
