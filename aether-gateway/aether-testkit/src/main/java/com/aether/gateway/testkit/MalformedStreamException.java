package com.aether.gateway.testkit;

/**
 * No longer thrown. A stream chunk that cannot be parsed used to leave a
 * real adapter as its JSON parser's exception, and this class stood in
 * for it. Since issue #187 every adapter reports it as a
 * {@code ProviderStreamException} with code
 * {@code provider_invalid_response}, and so does {@link Failure#malformedResponse()}.
 *
 * @deprecated assert on the {@code ProviderStreamException} instead.
 */
@Deprecated
public final class MalformedStreamException extends RuntimeException {

    public MalformedStreamException(String message) {
        super(message);
    }
}
