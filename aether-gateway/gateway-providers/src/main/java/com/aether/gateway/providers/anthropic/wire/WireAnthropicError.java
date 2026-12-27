package com.aether.gateway.providers.anthropic.wire;

/** The {@code error} object of a Messages API error: {@code type} is e.g. "overloaded_error". */
public record WireAnthropicError(String type, String message) {
}
