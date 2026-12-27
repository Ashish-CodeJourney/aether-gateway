package com.aether.gateway.core.domain;

/** An attribution header carried a value the gateway will not record. */
public class InvalidAttributionException extends IllegalArgumentException {

    public static final String ERROR_CODE = "invalid_attribution";

    public InvalidAttributionException(String message) {
        super(message);
    }
}
