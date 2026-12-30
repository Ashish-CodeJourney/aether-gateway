package com.aether.gateway.testkit.cassette;

/**
 * Thrown when a recording is closed and must not be kept: the cassette
 * it would write still contains a configured secret, part of one, or text
 * shaped like an API key, or a provider refused the key it was called
 * with. Nothing is written, and the message does not repeat the secret.
 */
public final class CassetteSecretException extends RuntimeException {

    CassetteSecretException(String message) {
        super(message);
    }
}
