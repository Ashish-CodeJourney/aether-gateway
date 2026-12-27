package com.aether.gateway.testkit.cassette;

/** Thrown when a session is opened for replay and its cassette does not exist. */
public final class CassetteNotFoundException extends RuntimeException {

    CassetteNotFoundException(String message) {
        super(message);
    }
}
