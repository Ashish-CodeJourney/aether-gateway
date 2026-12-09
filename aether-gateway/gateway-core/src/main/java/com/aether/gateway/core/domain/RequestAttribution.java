package com.aether.gateway.core.domain;

import java.util.regex.Pattern;

/**
 * Issue #109: the end customer and product feature a caller attributes a
 * request's cost to, from the optional {@code X-Aether-Customer-Id} and
 * {@code X-Aether-Feature-Id} headers. Either may be absent (null).
 */
public record RequestAttribution(String customerId, String featureId) {

    public static final String CUSTOMER_HEADER = "X-Aether-Customer-Id";
    public static final String FEATURE_HEADER = "X-Aether-Feature-Id";
    public static final int MAX_LENGTH = 128;
    public static final RequestAttribution NONE = new RequestAttribution(null, null);

    private static final Pattern ALLOWED = Pattern.compile("[A-Za-z0-9._:@-]{1," + MAX_LENGTH + "}");

    public static RequestAttribution fromHeaders(String customerHeader, String featureHeader) {
        return new RequestAttribution(valid(CUSTOMER_HEADER, customerHeader), valid(FEATURE_HEADER, featureHeader));
    }

    private static String valid(String header, String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.strip();
        if (!ALLOWED.matcher(value).matches()) {
            throw new InvalidAttributionException(header + " must be 1-" + MAX_LENGTH
                    + " characters of letters, digits and . _ : @ -");
        }
        return value;
    }
}
