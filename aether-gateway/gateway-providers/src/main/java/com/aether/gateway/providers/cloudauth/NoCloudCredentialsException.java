package com.aether.gateway.providers.cloudauth;

public final class NoCloudCredentialsException extends RuntimeException {

    public NoCloudCredentialsException(String message) {
        super(message);
    }
}
