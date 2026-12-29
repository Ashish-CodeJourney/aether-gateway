package com.aether.gateway.mockprovider;

import java.util.regex.Pattern;

public record MockFailure(int httpStatus, String errorCode, boolean malformedBody, long artificialDelayMs) {

    /** An error object under a 200: in place of the answer, or of the next chunk of a stream. */
    public static final String STREAM_ERROR = "stream_error";
    /** An answer that ends because the provider's filter blocked it. */
    public static final String CONTENT_FILTER = "content_filter";

    private static final Pattern ERROR_STATUS = Pattern.compile("[45]\\d\\d");

    /** Whether the provider answers 200 and the failure is in the answer itself. */
    public boolean insideTheAnswer() {
        return STREAM_ERROR.equals(errorCode) || CONTENT_FILTER.equals(errorCode);
    }

    private static MockFailure forStatus(String mode) {
        if (!ERROR_STATUS.matcher(mode).matches()) {
            throw new IllegalArgumentException("Unknown X-Mock-Fail mode: " + mode);
        }
        return new MockFailure(Integer.parseInt(mode), "status_" + mode, false, 0);
    }

    public static MockFailure forMode(String mode) {
        return switch (mode) {
            case "429" -> new MockFailure(429, "rate_limited", false, 0);
            case "500" -> new MockFailure(500, "internal_error", false, 0);
            case "503" -> new MockFailure(503, "service_unavailable", false, 0);
            case "malformed" -> new MockFailure(200, "malformed_response", true, 0);
            case "timeout" -> new MockFailure(504, "timeout", false, 30_000);
            case STREAM_ERROR, CONTENT_FILTER -> new MockFailure(200, mode, false, 0);
            default -> forStatus(mode);
        };
    }
}
