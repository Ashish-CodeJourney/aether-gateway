package com.aether.gateway.testkit.cassette;

/** How a recorded stream ended. */
public sealed interface StreamEnd {

    /** The provider finished the stream. */
    record Completed() implements StreamEnd {
    }

    /** The caller stopped reading before the provider finished. */
    record Cancelled() implements StreamEnd {
    }

    /** The provider failed the stream; replayed as the same {@code ProviderStreamException}. */
    record ProviderFailure(int status, String code, String message, boolean retryable) implements StreamEnd {
    }

    /**
     * The stream failed with something other than a provider error, such
     * as a chunk that could not be parsed. {@code exception} is the class
     * name of what was thrown; replayed as a {@link ReplayedStreamException}.
     */
    record OtherFailure(String exception, String message) implements StreamEnd {
    }
}
