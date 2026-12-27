package com.aether.gateway.testkit.cassette;

/**
 * A cassette that cannot be read: it is not JSON, not a cassette, written
 * in a newer format than this TestKit knows, or holds a field the format
 * does not have.
 */
public final class CassetteFormatException extends RuntimeException {

    public CassetteFormatException(String message) {
        super(message);
    }

    CassetteFormatException(String message, Throwable cause) {
        super(message, cause);
    }
}
