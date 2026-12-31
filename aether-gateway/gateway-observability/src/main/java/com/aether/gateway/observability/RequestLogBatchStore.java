package com.aether.gateway.observability;

import com.aether.gateway.core.domain.RequestLogEntry;

import java.util.List;

/** Where a {@link QueuedRequestLog} writes its rows. Called by one thread at a time. */
public interface RequestLogBatchStore {

    /**
     * Writes every row or, when it throws, none of them. The same rows may
     * come again after a failure of which the store does not know whether
     * they were kept; they must not be stored twice.
     */
    void write(List<RequestLogEntry> rows);

    /**
     * Whether {@link #write} failed because the store cannot be reached or
     * cannot write at the moment, so that the same rows may succeed later.
     * Any other failure is taken to be the fault of one of the rows.
     */
    boolean isUnavailable(Throwable failure);
}
