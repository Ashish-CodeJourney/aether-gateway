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
 * The current master key can instead come from a mounted file or be
 * unwrapped by AWS KMS ({@code aether.credentials.master-key-source}).
 */
@Configuration(proxyBeanMethods = false)
public class ProviderCredentialsConfig {

    @Bean
    public ProviderCredentialVault providerCredentialVault(
            ProviderCredentialStorePort providerCredentialStorePort,
            @Value("${aether.credentials.master-key-source:env}") String masterKeySource,
            @Value("${aether.credentials.master-key:}") String masterKey,
            @Value("${aether.credentials.master-key-file:}") String masterKeyFile,
            @Value("${aether.credentials.kms.wrapped-master-key:}") String kmsWrappedMasterKey,
            @Value("${aether.credentials.kms.region:}") String kmsRegion,
            @Value("${aether.credentials.kms.key-id:}") String kmsKeyId,
            @Value("${aether.credentials.kms.endpoint:}") String kmsEndpoint,
            @Value("${aether.credentials.master-key-id:primary}") String masterKeyId,
            @Value("${aether.credentials.retired-master-keys:}") String retiredMasterKeys,
            @Value("${aether.credentials.cache-ttl:PT30S}") java.time.Duration cacheTtl) {
        com.aether.gateway.core.port.MasterKeySource source = MasterKeySourceSelection.select(
                new MasterKeySourceSelection.Settings(masterKeySource, masterKey, masterKeyFile, kmsWrappedMasterKey, kmsRegion,
                        kmsKeyId, kmsEndpoint),
                System.getenv(), java.nio.file.Path.of(System.getProperty("user.home")));
        return new ProviderCredentialVault(providerCredentialStorePort,
                MasterKeyring.fromSource(source, masterKeyId, retiredMasterKeys), InstantSource.system(), cacheTtl);
    }

    @Bean
    public com.aether.gateway.core.domain.credentials.ProviderKeyMappings providerKeyMappings(
            com.aether.gateway.core.port.ProviderKeyMappingStorePort providerKeyMappingStorePort,
            @Value("${aether.credentials.cache-ttl:PT30S}") java.time.Duration cacheTtl) {
        return new com.aether.gateway.core.domain.credentials.ProviderKeyMappings(
                providerKeyMappingStorePort, InstantSource.system(), cacheTtl);
    }
}
