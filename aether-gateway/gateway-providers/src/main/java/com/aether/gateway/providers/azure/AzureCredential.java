package com.aether.gateway.providers.azure;

import org.springframework.http.HttpHeaders;

import java.util.function.Supplier;

/**
 * How an {@code azure-openai} request is authorised: the resource's
 * {@code api-key} header, or a Microsoft Entra ID bearer token. Tokens are
 * read on every request from a caching supplier, so a refreshed token
 * applies to the next call.
 */
@FunctionalInterface
public interface AzureCredential {

    void authorize(HttpHeaders headers);

    static AzureCredential apiKey(String apiKey) {
        return headers -> {
            if (apiKey != null && !apiKey.isBlank()) {
                headers.set("api-key", apiKey);
            }
        };
    }

    static AzureCredential entra(Supplier<String> tokens) {
        return headers -> headers.setBearerAuth(tokens.get());
    }
}
