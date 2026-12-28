package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.UnmatchedRequestError;
import com.aether.gateway.testkit.cassette.CassetteMismatchError;

import java.util.List;
import java.util.Optional;

/** Errors that fail a test although the application caught them. */
final class Swallowed {

    private Swallowed() {
    }

    static Optional<AssertionError> unmatchedRequest(List<UnmatchedRequestError> unmatched) {
        return first("A MockLlm received a request that no scripted rule matches, and the test did not fail on it. Was the error caught?", unmatched);
    }

    static Optional<AssertionError> mismatch(List<CassetteMismatchError> mismatches) {
        return first("A request matched no recording in the cassette, and the test did not fail on it. Was the error caught?", mismatches);
    }

    private static Optional<AssertionError> first(String what, List<? extends Throwable> errors) {
        return errors.stream().findFirst().map(first -> {
            AssertionError failure = new AssertionError(what + "\n\n" + first.getMessage(), first);
            errors.stream().skip(1).forEach(failure::addSuppressed);
            return failure;
        });
    }
}
