package com.aether.gateway.cache;

import java.io.IOException;

/**
 * A model file whose bytes are not the ones the release pins. Unlike an
 * unreachable source this is never retried: asking the same source again
 * would return the same wrong file, and loading it is not an option.
 */
public class EmbeddingModelChecksumException extends IOException {

    public EmbeddingModelChecksumException(String message) {
        super(message);
    }
}
