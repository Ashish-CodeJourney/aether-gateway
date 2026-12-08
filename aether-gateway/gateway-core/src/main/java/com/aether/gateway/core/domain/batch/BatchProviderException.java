package com.aether.gateway.core.domain.batch;

/** Issue #26: a provider's batch API refused or failed a call; {@code status} is the HTTP status to relay (502 when unreachable). */
public class BatchProviderException extends RuntimeException {

    private final int status;

    public BatchProviderException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
