package com.aether.gateway.core.domain.credentials;

public class CredentialStorageDisabledException extends RuntimeException {

    public CredentialStorageDisabledException() {
        super("Provider credential storage is disabled: set AETHER_CREDENTIALS_MASTER_KEY to a Base64 256-bit key");
    }
}
