package com.aether.gateway.providers.cloudauth;

import java.time.Instant;

public record Expiring<T>(T value, Instant expiresAt) {

    public static <T> Expiring<T> never(T value) {
        return new Expiring<>(value, Instant.MAX);
    }
}
