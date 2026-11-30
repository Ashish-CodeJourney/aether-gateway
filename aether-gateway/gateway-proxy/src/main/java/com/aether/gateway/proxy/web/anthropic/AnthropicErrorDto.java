package com.aether.gateway.proxy.web.anthropic;

public record AnthropicErrorDto(String type, Detail error) {

    public static AnthropicErrorDto of(String errorType, String message) {
        return new AnthropicErrorDto("error", new Detail(errorType, message));
    }

    public record Detail(String type, String message) {
    }
}
