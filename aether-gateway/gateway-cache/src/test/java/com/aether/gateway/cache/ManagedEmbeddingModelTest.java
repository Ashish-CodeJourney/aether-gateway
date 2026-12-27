package com.aether.gateway.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aether.gateway.cache.ManagedEmbeddingModel.State;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class ManagedEmbeddingModelTest {

    private static final Embedder EMBEDDER = text -> new float[] {1f, 2f};
    private static final Duration FAST = Duration.ofMillis(5);

    private final List<ManagedEmbeddingModel> started = new ArrayList<>();
    private final ListAppender<ILoggingEvent> log = new ListAppender<>();
    private final AtomicInteger attempts = new AtomicInteger();

    @BeforeEach
    void captureTheLog() {
        log.start();
        ((Logger) LoggerFactory.getLogger(ManagedEmbeddingModel.class)).addAppender(log);
    }

    @AfterEach
    void stopEverything() {
        started.forEach(ManagedEmbeddingModel::close);
        ((Logger) LoggerFactory.getLogger(ManagedEmbeddingModel.class)).detachAppender(log);
    }

    private static EmbeddingModelSettings settings(boolean enabled, boolean required) {
        return new EmbeddingModelSettings(enabled, required, Optional.empty(), Optional.empty(), Path.of("unused"), FAST);
    }

    private ManagedEmbeddingModel start(EmbeddingModelSettings settings, ManagedEmbeddingModel.Loader loader) {
        ManagedEmbeddingModel model = ManagedEmbeddingModel.start(settings, loader);
        started.add(model);
        return model;
    }

    /** Fails with each given failure in turn, then loads. */
    private ManagedEmbeddingModel.Loader failingWith(Exception... failures) {
        return () -> {
            int attempt = attempts.getAndIncrement();
            if (attempt < failures.length) {
                throw failures[attempt];
            }
            return EMBEDDER;
        };
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("condition was not met within 5 s").isLessThan(deadline);
            Thread.sleep(5);
        }
    }

    private List<ILoggingEvent> logged(Level level) {
        return List.copyOf(log.list).stream().filter(event -> event.getLevel() == level).toList();
    }

    @Test
    void aModelThatLoadsIsReadyWhenStartReturns() {
        ManagedEmbeddingModel model = start(settings(true, false), failingWith());

        assertThat(model.status().state()).isEqualTo(State.READY);
        assertThat(model.current()).containsSame(EMBEDDER);
        assertThat(logged(Level.WARN)).isEmpty();
    }

    @Test
    void withTheSemanticCacheDisabledTheModelIsNeverLoaded() throws InterruptedException {
        ManagedEmbeddingModel model = start(settings(false, true), failingWith());

        Thread.sleep(50);

        assertThat(model.status().state()).isEqualTo(State.DISABLED);
        assertThat(model.current()).isEmpty();
        assertThat(attempts).hasValue(0);
    }

    @Test
    void aModelThatCannotBeFetchedLeavesTheGatewayRunningWithoutIt() {
        CountDownLatch never = new CountDownLatch(1);
        ManagedEmbeddingModel model = start(settings(true, false), () -> {
            if (attempts.getAndIncrement() > 0) {
                never.await();
            }
            throw new IOException("Could not download https://models.test/model.onnx after 4 attempts: HTTP 503");
        });

        assertThat(model.status().state()).isEqualTo(State.UNAVAILABLE);
        assertThat(model.status().cause()).contains("https://models.test/model.onnx").contains("HTTP 503");
        assertThat(model.current()).isEmpty();
        never.countDown();
    }

    @Test
    void theStartupWarningNamesTheCauseAndTheSettingsThatFixIt() {
        start(settings(true, false), failingWith(new IOException("Could not download https://models.test/model.onnx: HTTP 503")));

        assertThat(logged(Level.WARN)).singleElement().satisfies(event -> assertThat(event.getFormattedMessage())
                .contains("semantic cache is off")
                .contains("HTTP 503")
                .contains("AETHER_CACHE_EMBEDDING_MODEL_DIR")
                .contains("AETHER_CACHE_EMBEDDING_MIRROR_URL")
                .contains("AETHER_CACHE_SEMANTIC_REQUIRED"));
    }

    @Test
    void theModelIsRetriedInTheBackgroundAndTurnsTheSemanticCacheOnWhenItLoads() throws InterruptedException {
        ManagedEmbeddingModel model = start(settings(true, false),
                failingWith(new IOException("HTTP 503"), new IOException("HTTP 503"), new IOException("HTTP 503")));

        await(() -> model.status().state() == State.READY);

        assertThat(model.current()).containsSame(EMBEDDER);
        assertThat(model.status().cause()).isEmpty();
        assertThat(attempts).hasValue(4);
    }

    @Test
    void failedRetriesDoNotRepeatTheWarning() throws InterruptedException {
        ManagedEmbeddingModel model = start(settings(true, false),
                failingWith(new IOException("HTTP 503"), new IOException("HTTP 503"), new IOException("HTTP 503")));

        await(() -> model.status().state() == State.READY);

        assertThat(logged(Level.WARN)).hasSize(1);
        assertThat(logged(Level.INFO)).singleElement()
                .satisfies(event -> assertThat(event.getFormattedMessage()).contains("semantic cache is on"));
    }

    @Test
    void noCallerWaitsForALoadInProgress() throws InterruptedException {
        CountDownLatch retryStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ManagedEmbeddingModel model = start(settings(true, false), () -> {
            if (attempts.getAndIncrement() == 0) {
                throw new IOException("HTTP 503");
            }
            retryStarted.countDown();
            release.await();
            return EMBEDDER;
        });
        assertThat(retryStarted.await(5, TimeUnit.SECONDS)).isTrue();

        long asked = System.nanoTime();
        Optional<Embedder> whileLoading = model.current();
        State stateWhileLoading = model.status().state();
        Duration waited = Duration.ofNanos(System.nanoTime() - asked);

        assertThat(whileLoading).isEmpty();
        assertThat(stateWhileLoading).isEqualTo(State.UNAVAILABLE);
        assertThat(waited).isLessThan(Duration.ofMillis(500));
        release.countDown();
        await(() -> model.current().isPresent());
    }

    @Test
    void aChecksumMismatchIsLoggedAsAnErrorAndNeverRetried() throws InterruptedException {
        ManagedEmbeddingModel model = start(settings(true, false),
                failingWith(new EmbeddingModelChecksumException("Refusing model.onnx from https://models.test: SHA-256 is abc, expected def")));

        Thread.sleep(100);

        assertThat(model.status().state()).isEqualTo(State.REFUSED);
        assertThat(model.status().cause()).contains("SHA-256 is abc, expected def");
        assertThat(model.current()).isEmpty();
        assertThat(attempts).hasValue(1);
        assertThat(logged(Level.ERROR)).singleElement().satisfies(event -> assertThat(event.getFormattedMessage())
                .contains("semantic cache is off")
                .contains("SHA-256 is abc, expected def")
                .contains("not be retried"));
        assertThat(logged(Level.WARN)).isEmpty();
    }

    @Test
    void aChecksumMismatchOnARetryStopsTheRetries() throws InterruptedException {
        ManagedEmbeddingModel model = start(settings(true, false),
                failingWith(new IOException("HTTP 503"), new EmbeddingModelChecksumException("SHA-256 is abc, expected def")));

        await(() -> model.status().state() == State.REFUSED);
        Thread.sleep(100);

        assertThat(attempts).hasValue(2);
        assertThat(model.current()).isEmpty();
        assertThat(logged(Level.ERROR)).hasSize(1);
    }

    @Test
    void whenTheSemanticCacheIsRequiredAModelThatCannotBeFetchedStopsTheStart() throws InterruptedException {
        assertThatThrownBy(() -> start(settings(true, true), failingWith(new IOException("HTTP 503"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("aether.cache.semantic.required")
                .hasMessageContaining("HTTP 503")
                .hasRootCauseInstanceOf(IOException.class);

        Thread.sleep(50);
        assertThat(attempts).as("a refused start leaves no retry behind").hasValue(1);
    }

    @Test
    void whenTheSemanticCacheIsRequiredAChecksumMismatchStopsTheStart() {
        assertThatThrownBy(() -> start(settings(true, true),
                failingWith(new EmbeddingModelChecksumException("SHA-256 is abc, expected def"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SHA-256 is abc, expected def");
    }

    @Test
    void closingStopsTheRetries() throws InterruptedException {
        ManagedEmbeddingModel model = start(settings(true, false), () -> {
            attempts.incrementAndGet();
            throw new IOException("HTTP 503");
        });
        await(() -> attempts.get() >= 3);

        model.close();
        Thread.sleep(50);
        int afterClose = attempts.get();
        Thread.sleep(100);

        assertThat(attempts).hasValue(afterClose);
    }

    @Test
    void theWaitBetweenRetriesDoublesUpToTenMinutes() {
        assertThat(ManagedEmbeddingModel.retryDelay(Duration.ofSeconds(30), 1)).isEqualTo(Duration.ofSeconds(30));
        assertThat(ManagedEmbeddingModel.retryDelay(Duration.ofSeconds(30), 2)).isEqualTo(Duration.ofSeconds(60));
        assertThat(ManagedEmbeddingModel.retryDelay(Duration.ofSeconds(30), 4)).isEqualTo(Duration.ofSeconds(240));
        assertThat(ManagedEmbeddingModel.retryDelay(Duration.ofSeconds(30), 6)).isEqualTo(Duration.ofMinutes(10));
        assertThat(ManagedEmbeddingModel.retryDelay(Duration.ofSeconds(30), 60)).isEqualTo(Duration.ofMinutes(10));
        assertThat(ManagedEmbeddingModel.retryDelay(Duration.ofMinutes(30), 1)).isEqualTo(Duration.ofMinutes(30));
    }

    @Test
    void anEmbedderThatIsAlreadyLoadedIsReady() {
        ManagedEmbeddingModel model = ManagedEmbeddingModel.ready(EMBEDDER);

        assertThat(model.status().state()).isEqualTo(State.READY);
        assertThat(model.current()).containsSame(EMBEDDER);
    }
}
