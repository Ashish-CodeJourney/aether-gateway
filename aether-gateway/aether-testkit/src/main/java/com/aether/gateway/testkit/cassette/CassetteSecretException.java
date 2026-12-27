package com.aether.gateway.testkit.cassette;

/**
 * Thrown when a recording is closed and the cassette it would write
 * still contains a configured secret or text shaped like an API key.
 * Nothing is written, and the message says where the secret is without
 * repeating it.
 */
public final class CassetteSecretException extends RuntimeException {

    CassetteSecretException(String message) {
        super(message);
    }
}
