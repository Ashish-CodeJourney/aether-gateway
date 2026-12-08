package com.aether.gateway.core.sigv4;

import java.util.Optional;

@FunctionalInterface
public interface AwsCredentialsProvider {

    Optional<AwsCredentials> resolve();

    static AwsCredentialsProvider fixed(AwsCredentials credentials) {
        Optional<AwsCredentials> resolved = Optional.ofNullable(credentials);
        return () -> resolved;
    }
}
