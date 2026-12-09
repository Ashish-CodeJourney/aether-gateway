package com.aether.gateway.admin.web;

/** Issue #115: credential metadata. Deliberately has no field that could hold the secret. */
public record ProviderCredentialDto(String name, String keyId, String createdAt, String updatedAt) {
}
