package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.port.ProviderKeyMappingStorePort;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryProviderKeyMappingStore implements ProviderKeyMappingStorePort {

    private final Map<String, Map<String, String>> mappingByKey = new ConcurrentHashMap<>();

    @Override
    public Map<String, String> find(String apiKeyId) {
        return mappingByKey.getOrDefault(apiKeyId, Map.of());
    }

    @Override
    public void save(String apiKeyId, Map<String, String> mapping) {
        mappingByKey.put(apiKeyId, Map.copyOf(mapping));
    }
}
