package com.aether.gateway.providers.bedrock;

import com.aether.gateway.core.domain.ProviderStreamException;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

final class BedrockStreamExceptions {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private BedrockStreamExceptions() {
    }

    static EventStreamDecoder.Message rejectingFailures(EventStreamDecoder.Message message) {
        Map<String, String> headers = message.headers();
        String messageType = headers.get(":message-type");
        if ("exception".equals(messageType) || "error".equals(messageType)) {
            String type = headers.getOrDefault(":exception-type", headers.get(":error-code"));
            throw toFailure(type, JSON.readTree(message.payload()).path("message").asString(""));
        }
        return message;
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
