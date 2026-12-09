package com.aether.gateway.core.domain.batch;

import java.util.List;

/**
 * Issue #26: what a batch is created from. A provider with a file API of
 * its own ({@link com.aether.gateway.core.port.BatchCapability#storesInput()})
 * gets {@code providerInputFileId}; any other provider gets the batch's
 * lines as domain {@code requests} and translates them itself.
 */
public record BatchSubmission(String providerInputFileId, List<BatchRequest> requests) {

    public BatchSubmission {
        requests = requests == null ? List.of() : List.copyOf(requests);
    }

    public static BatchSubmission ofFile(String providerInputFileId) {
        return new BatchSubmission(providerInputFileId, List.of());
    }

    public static BatchSubmission ofRequests(List<BatchRequest> requests) {
        return new BatchSubmission(null, requests);
    }
}
