package com.aether.gateway.core.domain;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A provider's machine-readable name for an error, such as
 * {@code invalid_api_key}. Only text that can be nothing but a name is
 * let through, because it is written to the log and a provider may quote
 * part of a key in anything longer.
 */
public final class ProviderErrorCode {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

    private ProviderErrorCode() {
    }

    /** The name itself when it is one, empty otherwise. */
    public static Optional<String> usable(Optional<String> code) {
        return code == null ? Optional.empty() : code.filter(text -> NAME.matcher(text).matches());
    }

    /** Kept for refused credentials only: any other failure tells its caller the whole message. */
    static Optional<String> usable(String errorCode, Optional<String> code) {
        return UpstreamFailure.AUTH_FAILED.equals(errorCode) ? usable(code) : Optional.empty();
    }
}
