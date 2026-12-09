package com.aether.gateway.router.credentials;

public class ProviderCredentialUnavailableException extends RuntimeException {

    public ProviderCredentialUnavailableException(String providerName, String credentialsRef) {
        super("Provider '" + providerName + "' references stored credential '" + credentialsRef + "', which does not exist");
    }
}
