package com.aether.gateway.providers.bedrock;

import com.aether.gateway.core.domain.ProviderStreamException;

final class BedrockStreamExceptions {

    private BedrockStreamExceptions() {
    }

    static ProviderStreamException toFailure(String exceptionType, String message) {
        int status = statusOf(exceptionType == null ? "" : exceptionType);
        boolean retryable = status == 408 || status == 429 || status >= 500;
        return new ProviderStreamException(status, "provider_error", exceptionType + ": " + message, retryable);
    }

    private static int statusOf(String exceptionType) {
        return switch (exceptionType) {
            case "throttlingException" -> 429;
            case "validationException" -> 400;
            case "modelTimeoutException" -> 408;
            case "modelStreamErrorException" -> 424;
            case "serviceUnavailableException" -> 503;
            default -> 500;
        };
    }
}
