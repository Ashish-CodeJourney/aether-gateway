package com.aether.gateway.testkit;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * How a reply is delivered when it is asked for as a stream: how its text
 * is cut into chunks, how long each chunk takes on the virtual clock, and
 * whether the stream breaks part-way. A non-streaming call ignores it.
 * Instances are immutable; every modifier returns a new one.
 */
public final class Streaming {

    private enum Split {
        BY_WORD, INTO_COUNT, BY_SIZE
    }

    private static final Pattern AFTER_WHITESPACE = Pattern.compile("(?<=\\s)");

    private final Split split;
    private final int amount;
    private final Duration delayBetweenChunks;
    private final Optional<Failure> failure;
    private final int failAfterChunks;

    private Streaming(Split split, int amount, Duration delayBetweenChunks, Optional<Failure> failure, int failAfterChunks) {
        this.split = split;
        this.amount = amount;
        this.delayBetweenChunks = delayBetweenChunks;
        this.failure = failure;
        this.failAfterChunks = failAfterChunks;
    }

    /** One chunk per word, each keeping its trailing space. The default. */
    public static Streaming byWord() {
        return new Streaming(Split.BY_WORD, 0, Duration.ZERO, Optional.empty(), 0);
    }

    /** The text cut into {@code count} chunks of equal length (the last may be shorter; fewer chunks if the text is shorter than {@code count}). */
    public static Streaming chunks(int count) {
        return new Streaming(Split.INTO_COUNT, requirePositive(count, "chunk count"), Duration.ZERO, Optional.empty(), 0);
    }

    /** The text cut into chunks of {@code characters} characters. */
    public static Streaming chunkSize(int characters) {
        return new Streaming(Split.BY_SIZE, requirePositive(characters, "chunk size"), Duration.ZERO, Optional.empty(), 0);
    }

    /** A slow stream: this much time passes on the virtual clock before every chunk after the first. */
    public Streaming delayBetweenChunks(Duration delay) {
        return new Streaming(split, amount, Durations.requireNotNegative(delay, "a delay"), failure, failAfterChunks);
    }

    /**
     * The stream delivers {@code chunks} chunks and then fails. With 0 it
     * fails before its first chunk, which the router treats like a failed
     * request and may fail over. After the first chunk the router is
     * committed to the provider, so the failure reaches the caller.
     * A failure that is an HTTP status cannot happen once a stream has
     * started; {@link Failure#errorInStream} is the same failure reported
     * inside it.
     */
    public Streaming failAfter(int chunks, Failure midStreamFailure) {
        if (chunks < 0) {
            throw new IllegalArgumentException("chunks must not be negative, got " + chunks);
        }
        if (chunks > 0 && midStreamFailure.isHttpStatus()) {
            throw new IllegalArgumentException(
                    "A provider cannot send an HTTP status after its stream has started. "
                            + "Use Failure.errorInStream(...), Failure.connectionReset(), Failure.timeout(...) or Failure.malformedResponse(), or fail after 0 chunks.");
        }
        return new Streaming(split, amount, delayBetweenChunks, Optional.of(midStreamFailure), chunks);
    }

    /** The connection is lost after {@code chunks} chunks: {@code failAfter(chunks, Failure.connectionReset())}. */
    public Streaming dropAfter(int chunks) {
        return failAfter(chunks, Failure.connectionReset());
    }

    /**
     * The stream ends after {@code chunks} chunks as if nothing were
     * wrong, without a finish reason. The gateway reports it as
     * {@code provider_connection_lost}, never as a complete answer.
     */
    public Streaming truncateAfter(int chunks) {
        return failAfter(chunks, Failure.incompleteStream());
    }

    Duration delayBetweenChunks() {
        return delayBetweenChunks;
    }

    Optional<Failure> failure() {
        return failure;
    }

    int failAfterChunks() {
        return failAfterChunks;
    }

    List<String> split(String text) {
        if (text.isEmpty()) {
            return List.of();
        }
        return switch (split) {
            case BY_WORD -> List.of(AFTER_WHITESPACE.split(text));
            case INTO_COUNT -> bySize(text, (text.length() + amount - 1) / amount);
            case BY_SIZE -> bySize(text, amount);
        };
    }

    private static List<String> bySize(String text, int size) {
        return IntStream.iterate(0, start -> start < text.length(), start -> start + size)
                .mapToObj(start -> text.substring(start, Math.min(text.length(), start + size)))
                .toList();
    }

    private static int requirePositive(int value, String what) {
        if (value <= 0) {
            throw new IllegalArgumentException(what + " must be positive, got " + value);
        }
        return value;
    }
}
