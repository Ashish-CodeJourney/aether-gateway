package com.aether.gateway.providers.cloudauth;

import com.aether.gateway.core.sigv4.AwsCredentials;

import java.util.Optional;

@FunctionalInterface
interface AwsCredentialSource {

    Optional<Expiring<AwsCredentials>> fetch();
}
