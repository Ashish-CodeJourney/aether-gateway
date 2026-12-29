package com.aether.gateway.providers.bedrock;

import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.providers.ReportedErrors;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.Optional;

final class BedrockStreamExceptions {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Its status is a 424, but Amazon's documentation says to retry it: the model failed, not the request. */
    private static final String MODEL_FAILED_WHILE_STREAMING = "modelStreamErrorException";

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
        String text = exceptionType + ": " + message;
        return (MODEL_FAILED_WHILE_STREAMING.equals(exceptionType)
                ? new UpstreamFailure(status, UpstreamFailure.PROVIDER_ERROR, text, true)
                : UpstreamFailure.httpStatus(status, text)).withProviderCode(Optional.ofNullable(exceptionType)).asStreamException();
    }

    private static int statusOf(String exceptionType) {
        return switch (exceptionType) {
            case "throttlingException" -> 429;
            case "validationException" -> 400;
            case "modelTimeoutException" -> 408;
            case MODEL_FAILED_WHILE_STREAMING -> 424;
            case "serviceUnavailableException" -> 503;
            default -> ReportedErrors.statusNamed(exceptionType);
        };
    }
}
