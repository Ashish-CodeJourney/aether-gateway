package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.credentials.StoredProviderCredential;

import java.util.List;
import java.util.Optional;

/** Issue #115: persistence for encrypted provider credentials. Implementations never see plaintext. */
public interface ProviderCredentialStorePort {

    boolean create(StoredProviderCredential credential);

    boolean replace(StoredProviderCredential credential);

    Optional<StoredProviderCredential> find(String name);

    List<StoredProviderCredential> list();

    boolean delete(String name);
}
