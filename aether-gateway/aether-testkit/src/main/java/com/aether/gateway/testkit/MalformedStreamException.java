package com.aether.gateway.testkit;

/**
 * What a stream fails with when the provider sends a chunk that cannot be
 * parsed. A real adapter lets its JSON parser's exception through, which
 * is not a {@code ProviderStreamException}, so the router ends the stream
 * with it and does not fail over. This class stands in for that parser
 * exception.
 */
public final class MalformedStreamException extends RuntimeException {

    public MalformedStreamException(String message) {
        super(message);
    }
}
