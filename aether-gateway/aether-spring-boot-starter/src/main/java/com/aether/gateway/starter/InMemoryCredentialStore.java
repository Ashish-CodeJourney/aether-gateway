package com.aether.gateway.starter;

import com.aether.gateway.core.domain.credentials.StoredProviderCredential;
import com.aether.gateway.core.port.ProviderCredentialStorePort;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Issue #115: the starter keeps stored provider credentials in memory unless the application defines its own store. */
final class InMemoryCredentialStore implements ProviderCredentialStorePort {

    private final Map<String, StoredProviderCredential> credentials = new ConcurrentHashMap<>();

    @Override
    public boolean create(StoredProviderCredential credential) {
        return credentials.putIfAbsent(credential.name(), credential) == null;
    }

    @Override
    public boolean replace(StoredProviderCredential credential) {
        return credentials.computeIfPresent(credential.name(), (name, existing) -> credential) != null;
    }

    @Override
    public Optional<StoredProviderCredential> find(String name) {
        return Optional.ofNullable(name).map(credentials::get);
    }

    @Override
    public List<StoredProviderCredential> list() {
        return credentials.values().stream().sorted(Comparator.comparing(StoredProviderCredential::name)).toList();
    }

    @Override
    public boolean delete(String name) {
        return name != null && credentials.remove(name) != null;
    }
}
