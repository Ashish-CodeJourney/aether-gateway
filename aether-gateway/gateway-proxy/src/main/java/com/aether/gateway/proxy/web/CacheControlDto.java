package com.aether.gateway.proxy.web;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record CacheControlDto(String type, String ttl) {
}
