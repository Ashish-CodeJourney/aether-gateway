package com.aether.gateway.starter.guide;

import com.aether.gateway.core.domain.credentials.ProviderCredentialVault;
import org.springframework.stereotype.Service;

@Service
record TeamCredentials(ProviderCredentialVault vault) {

    void store(String secretFromYourSecretManager) {
        vault.create("team-a-openai", secretFromYourSecretManager);
    }
}
