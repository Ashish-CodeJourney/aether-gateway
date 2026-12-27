package com.aether.gateway.cache;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The embedding model as the gateway holds it: possibly not there. The
 * model is loaded once when the gateway starts; if that fails the gateway
 * starts anyway with the semantic cache off, and the load is retried in
 * the background until it works. {@link #current()} never waits for any of
 * that, so no request is ever held up by the model.
 *
 * <p>A file that fails its checksum is a different matter from a source
 * that cannot be reached: it is logged as an error and not retried, since
 * the same source would serve the same file again.
 */
public final class ManagedEmbeddingModel implements AutoCloseable {

    public enum State {
        /** Turned off by configuration; the model was never loaded. */
        DISABLED,
        /** The first load is still running. */
        LOADING,
        /** Loaded; semantic matching is on. */
        READY,
        /** Could not be loaded yet; being retried in the background. */
        UNAVAILABLE,
        /** A file failed its checksum; not retried until the gateway restarts. */
        REFUSED
    }

    /** {@code cause} is why the model is not there, and empty when it is or was never wanted. */
    public record Status(State state, String cause) {
    }

    /** Fetches, verifies and loads the model. */
    @FunctionalInterface
    public interface Loader {

        Embedder load() throws Exception;
    }

    private record Holder(Status status, Optional<Embedder> embedder) {
    }

    private static final Logger log = LoggerFactory.getLogger(ManagedEmbeddingModel.class);
    private static final Duration LONGEST_WAIT = Duration.ofMinutes(10);
    private static final String UNAFFECTED = "Exact-match caching and every other part of the gateway are unaffected.";

    private final Loader loader;
    private final Duration retryBackoff;
    private volatile Holder holder;
    private volatile ScheduledExecutorService retries;
    private final AtomicInteger attempts = new AtomicInteger();

    private ManagedEmbeddingModel(Loader loader, Duration retryBackoff, Holder initial) {
        this.loader = loader;
        this.retryBackoff = retryBackoff;
        this.holder = initial;
    }

    /** The semantic cache turned off: nothing is loaded, now or later. */
    public static ManagedEmbeddingModel disabled() {
        return new ManagedEmbeddingModel(null, Duration.ZERO, new Holder(new Status(State.DISABLED, ""), Optional.empty()));
    }

    /** A model that is already loaded. */
    public static ManagedEmbeddingModel ready(Embedder embedder) {
        return new ManagedEmbeddingModel(null, Duration.ZERO, new Holder(new Status(State.READY, ""), Optional.of(embedder)));
    }

    /** Loads the model this release pins, from wherever {@code settings} says its files are. */
    public static ManagedEmbeddingModel start(EmbeddingModelSettings settings) {
        return start(settings, () -> new EmbeddingGenerator(
                EmbeddingModelFiles.load(EmbeddingModelManifest.pinned(), settings.source())));
    }

    /**
     * Makes one attempt to load the model before returning.
     *
     * @throws IllegalStateException the attempt failed and {@code settings.required()} is set
     */
    public static ManagedEmbeddingModel start(EmbeddingModelSettings settings, Loader loader) {
        if (!settings.enabled()) {
            return disabled();
        }
        var model = new ManagedEmbeddingModel(
                loader, settings.retryBackoff(), new Holder(new Status(State.LOADING, ""), Optional.empty()));
        try {
            model.load();
        } catch (Exception failure) {
            if (settings.required()) {
                throw new IllegalStateException(
                        "aether.cache.semantic.required is true and the embedding model could not be loaded: "
                                + describe(failure),
                        failure);
            }
            model.startWithout(failure);
        }
        return model;
    }

    /** The loaded model, or empty while there is none. Never blocks. */
    public Optional<Embedder> current() {
        return holder.embedder();
    }

    public Status status() {
        return holder.status();
    }

    @Override
    public void close() {
        ScheduledExecutorService running = retries;
        if (running != null) {
            running.shutdownNow();
        }
    }

    /** The wait after the given number of failed attempts: {@code first}, doubling, never more than ten minutes. */
    static Duration retryDelay(Duration first, int attempt) {
        Duration longest = first.compareTo(LONGEST_WAIT) > 0 ? first : LONGEST_WAIT;
        Duration delay = first;
        for (int doubled = 1; doubled < attempt && delay.compareTo(longest) < 0; doubled++) {
            delay = delay.multipliedBy(2);
        }
        return delay.compareTo(longest) > 0 ? longest : delay;
    }

    private void load() throws Exception {
        attempts.incrementAndGet();
        Embedder embedder = loader.load();
        holder = new Holder(new Status(State.READY, ""), Optional.of(embedder));
    }

    private void startWithout(Exception failure) {
        if (refuse(failure)) {
            return;
        }
        holder = new Holder(new Status(State.UNAVAILABLE, describe(failure)), Optional.empty());
        log.warn("The semantic cache is off: the embedding model could not be loaded ({}). {} "
                        + "The load is retried in the background, first in {}, and the semantic cache turns on when it "
                        + "succeeds. To fix it, set AETHER_CACHE_EMBEDDING_MODEL_DIR to a directory holding the model "
                        + "files, or AETHER_CACHE_EMBEDDING_MIRROR_URL to a mirror this host can reach. "
                        + "Set AETHER_CACHE_SEMANTIC_REQUIRED=true to refuse to start instead, or "
                        + "AETHER_CACHE_SEMANTIC_ENABLED=false to run without the model on purpose.",
                describe(failure), UNAFFECTED, retryBackoff);
        retries = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "aether-embedding-model-retry");
            thread.setDaemon(true);
            return thread;
        });
        scheduleRetry();
    }

    private void scheduleRetry() {
        Duration delay = retryDelay(retryBackoff, attempts.get());
        try {
            retries.schedule(this::retry, delay.toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException closed) {
            log.debug("Not retrying the embedding model: the gateway is shutting down");
        }
    }

    private void retry() {
        try {
            load();
            log.info("The semantic cache is on: the embedding model loaded on attempt {}", attempts.get());
            retries.shutdown();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            if (Thread.currentThread().isInterrupted() || refuse(failure)) {
                return;
            }
            holder = new Holder(new Status(State.UNAVAILABLE, describe(failure)), Optional.empty());
            log.debug("The embedding model is still unavailable after attempt {}: {}", attempts.get(), describe(failure));
            scheduleRetry();
        }
    }

    /** A checksum failure ends the attempts; anything else is worth trying again. */
    private boolean refuse(Exception failure) {
        if (checksumFailure(failure).isEmpty()) {
            return false;
        }
        holder = new Holder(new Status(State.REFUSED, describe(failure)), Optional.empty());
        log.error("The semantic cache is off: a file of the embedding model failed its checksum and was not loaded ({}). "
                        + "{} This will not be retried: the same source would serve the same file. Check where the file "
                        + "came from (AETHER_CACHE_EMBEDDING_MODEL_DIR or AETHER_CACHE_EMBEDDING_MIRROR_URL), replace it "
                        + "with the pinned one and restart the gateway.",
                describe(failure), UNAFFECTED);
        ScheduledExecutorService running = retries;
        if (running != null) {
            running.shutdown();
        }
        return true;
    }

    private static Optional<Throwable> checksumFailure(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof EmbeddingModelChecksumException) {
                return Optional.of(current);
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return Optional.empty();
    }

    /** The failure's message followed by whatever its causes add to it. */
    private static String describe(Throwable failure) {
        Throwable start = checksumFailure(failure).orElse(failure);
        StringBuilder description = new StringBuilder(messageOf(start));
        for (Throwable cause = start.getCause(); cause != null && cause != cause.getCause(); cause = cause.getCause()) {
            String message = messageOf(cause);
            if (description.indexOf(message) < 0) {
                description.append(": ").append(message);
            }
        }
        return description.toString();
    }

    private static String messageOf(Throwable failure) {
        return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    }
}
