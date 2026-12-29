package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.cassette.CassetteMismatchError;

import java.util.List;
import java.util.Optional;

/** Errors that fail a test although the application caught them. */
final class Swallowed {

    private Swallowed() {
    }

    static Optional<AssertionError> mismatch(List<CassetteMismatchError> mismatches) {
        return mismatches.stream().findFirst().map(first -> {
            AssertionError failure = new AssertionError(
                    "A request matched no recording in the cassette, and the test did not fail on it. Was the error caught?\n\n" + first.getMessage(), first);
            mismatches.stream().skip(1).forEach(failure::addSuppressed);
            return failure;
        });
    }
}
