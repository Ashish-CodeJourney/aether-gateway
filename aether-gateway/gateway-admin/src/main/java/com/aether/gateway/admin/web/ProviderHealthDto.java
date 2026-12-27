package com.aether.gateway.admin.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * One entry of {@code GET /admin/providers/health}. {@code credentials}
 * is {@code ok} or {@code missing} (issue #198); when missing,
 * {@code credentials_detail} names the variable or stored credential,
 * never a value. {@code address} is {@code ok}, {@code unverified} (a
 * host has not resolved yet) or {@code refused} (it resolves to an
 * address the gateway may not open), with the reason in
 * {@code address_detail} (issue #199).
 */
public record ProviderHealthDto(
        String provider,
        String model,
        String state,
        String credentials,
        @JsonInclude(JsonInclude.Include.NON_NULL) @JsonProperty("credentials_detail") String credentialsDetail,
        String address,
        @JsonInclude(JsonInclude.Include.NON_NULL) @JsonProperty("address_detail") String addressDetail) {
}
