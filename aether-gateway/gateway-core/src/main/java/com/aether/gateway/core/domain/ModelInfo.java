package com.aether.gateway.core.domain;

/** A model the gateway serves. {@code status} is currently always "healthy". */
public record ModelInfo(String id, String status) {
}
