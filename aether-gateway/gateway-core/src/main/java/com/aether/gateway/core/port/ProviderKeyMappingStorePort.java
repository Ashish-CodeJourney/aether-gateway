package com.aether.gateway.core.port;

import java.util.Map;

/**
 * Issue #115: per API key "bring your own provider key" mappings, from a
 * routing.yaml provider name to the name of a stored provider credential.
 * An empty map means the key uses every provider's own credential.
 */
public interface ProviderKeyMappingStorePort {

    ProviderKeyMappingStorePort EMPTY = new ProviderKeyMappingStorePort() {
        @Override
        public Map<String, String> find(String apiKeyId) {
            return Map.of();
        }

        @Override
        public void save(String apiKeyId, Map<String, String> mapping) {
            throw new UnsupportedOperationException("no provider key mapping store is configured");
        }
    };

    Map<String, String> find(String apiKeyId);

    void save(String apiKeyId, Map<String, String> mapping);
}
