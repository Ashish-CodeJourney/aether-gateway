package com.aether.gateway.core.domain;

import java.util.Optional;
import java.util.regex.Pattern;

public record SessionId(String value) {

    public static final int MAX_LENGTH = 128;
    private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9._:-]{1," + MAX_LENGTH + "}");

    public SessionId {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw new IllegalArgumentException(
                    "X-Aether-Session-Id must be 1-" + MAX_LENGTH + " characters of letters, digits, '.', '_', ':' or '-'");
        }
    }

    public static SessionId parse(String headerValue) {
        return new SessionId(headerValue);
    }

    public static Optional<SessionId> fromHeader(String headerValue) {
        return Optional.ofNullable(headerValue).map(SessionId::parse);
    }
}
