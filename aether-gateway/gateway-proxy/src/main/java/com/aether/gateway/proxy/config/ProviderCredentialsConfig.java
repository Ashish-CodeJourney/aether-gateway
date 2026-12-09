package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.credentials.MasterKeyring;
import com.aether.gateway.core.domain.credentials.ProviderCredentialVault;
import com.aether.gateway.core.port.ProviderCredentialStorePort;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.InstantSource;

/**
 * Issue #115: the encrypted provider-credential vault. With no
 * {@code aether.credentials.master-key} the vault is disabled - the admin
 * API answers 503 and providers keep reading env-var keys as before.
 */
@Configuration(proxyBeanMethods = false)
public class ProviderCredentialsConfig {

    @Bean
    public ProviderCredentialVault providerCredentialVault(
            ProviderCredentialStorePort providerCredentialStorePort,
            @Value("${aether.credentials.master-key:}") String masterKey,
            @Value("${aether.credentials.master-key-id:primary}") String masterKeyId,
            @Value("${aether.credentials.retired-master-keys:}") String retiredMasterKeys,
            @Value("${aether.credentials.cache-ttl:PT30S}") java.time.Duration cacheTtl) {
        return new ProviderCredentialVault(providerCredentialStorePort,
                MasterKeyring.cipher(masterKey, masterKeyId, retiredMasterKeys), InstantSource.system(), cacheTtl);
    }

    @Bean
    public com.aether.gateway.core.domain.credentials.ProviderKeyMappings providerKeyMappings(
            com.aether.gateway.core.port.ProviderKeyMappingStorePort providerKeyMappingStorePort,
            @Value("${aether.credentials.cache-ttl:PT30S}") java.time.Duration cacheTtl) {
        return new com.aether.gateway.core.domain.credentials.ProviderKeyMappings(
                providerKeyMappingStorePort, InstantSource.system(), cacheTtl);
    }
}
