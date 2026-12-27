package com.aether.gateway.proxy.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.cache.EmbeddingModelChecksumException;
import com.aether.gateway.cache.EmbeddingModelSettings;
import com.aether.gateway.cache.ManagedEmbeddingModel;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.context.support.StaticApplicationContext;

class SemanticCacheStatusTest {

    private static final List<String> STATES = List.of("ready", "loading", "unavailable", "refused", "disabled");

    private final MeterRegistry registry = new SimpleMeterRegistry();
    private final AtomicInteger attempts = new AtomicInteger();
    private ManagedEmbeddingModel model;

    @AfterEach
    void stopRetrying() {
        if (model != null) {
            model.close();
        }
    }

    private static EmbeddingModelSettings settings() {
        return new EmbeddingModelSettings(
                true, false, Optional.empty(), Optional.empty(), Path.of("unused"), Duration.ofMillis(5));
    }

    private SemanticCacheStatus statusOf(ManagedEmbeddingModel model) {
        this.model = model;
        var context = new StaticApplicationContext();
        if (model != null) {
            context.getBeanFactory().registerSingleton("embeddingModel", model);
        }
        ObjectProvider<ManagedEmbeddingModel> provider = context.getBeanProvider(ManagedEmbeddingModel.class);
        SemanticCacheStatus status = new SemanticCacheStatus(provider);
        status.bindTo(registry);
        return status;
    }

    private double gauge(String state) {
        return registry.get("aether_gateway_semantic_cache_state").tag("state", state).gauge().value();
    }

    private void assertOnlyStateIs(String expected) {
        assertThat(STATES).allSatisfy(state -> assertThat(gauge(state))
                .as("aether_gateway_semantic_cache_state{state=\"%s\"}", state)
                .isEqualTo(state.equals(expected) ? 1.0 : 0.0));
    }

    @Test
    void aLoadedModelReportsReadyAndSemanticMatchingOn() {
        SemanticCacheStatus status = statusOf(ManagedEmbeddingModel.ready(text -> new float[] {1f}));

        Health health = status.health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("state", "ready").containsEntry("semanticMatching", true);
        assertOnlyStateIs("ready");
    }

    @Test
    void aModelThatCouldNotBeFetchedReportsUnavailableWithoutFailingHealth() {
        CountDownLatch never = new CountDownLatch(1);
        SemanticCacheStatus status = statusOf(ManagedEmbeddingModel.start(settings(), () -> {
            if (attempts.getAndIncrement() > 0) {
                never.await();
            }
            throw new IOException("HTTP 503");
        }));

        Health health = status.health();

        assertThat(health.getStatus()).as("a missing model must never take the gateway out of rotation").isEqualTo(Status.UP);
        assertThat(health.getDetails())
                .containsEntry("state", "unavailable")
                .containsEntry("semanticMatching", false)
                .containsEntry("retrying", true);
        assertOnlyStateIs("unavailable");
    }

    @Test
    void recoveryShowsInHealthAndInTheMetricWithoutRebinding() throws InterruptedException {
        CountDownLatch arrive = new CountDownLatch(1);
        SemanticCacheStatus status = statusOf(ManagedEmbeddingModel.start(settings(), () -> {
            if (attempts.getAndIncrement() == 0) {
                throw new IOException("HTTP 503");
            }
            arrive.await();
            return text -> new float[] {1f};
        }));
        assertOnlyStateIs("unavailable");

        arrive.countDown();
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (gauge("ready") != 1.0) {
            assertThat(System.nanoTime()).as("the model did not load within 5 s").isLessThan(deadline);
            Thread.sleep(5);
        }

        assertThat(status.health().getDetails()).containsEntry("state", "ready").containsEntry("semanticMatching", true);
        assertOnlyStateIs("ready");
    }

    @Test
    void aRefusedModelReportsRefusedAndThatItIsNotRetried() {
        SemanticCacheStatus status = statusOf(ManagedEmbeddingModel.start(settings(), () -> {
            throw new EmbeddingModelChecksumException("SHA-256 is abc, expected def");
        }));

        Health health = status.health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails())
                .containsEntry("state", "refused")
                .containsEntry("semanticMatching", false)
                .containsEntry("retrying", false);
        assertOnlyStateIs("refused");
    }

    @Test
    void theCauseStaysInTheLogAndOutOfTheUnauthenticatedHealthEndpoint() {
        SemanticCacheStatus status = statusOf(ManagedEmbeddingModel.start(settings(), () -> {
            throw new EmbeddingModelChecksumException("Refusing model.onnx from https://mirror.internal/models/model.onnx");
        }));

        assertThat(status.health().getDetails().toString()).doesNotContain("mirror.internal");
    }

    @Test
    void aDisabledSemanticCacheReportsDisabled() {
        SemanticCacheStatus status = statusOf(ManagedEmbeddingModel.disabled());

        assertThat(status.health().getStatus()).isEqualTo(Status.UP);
        assertThat(status.health().getDetails()).containsEntry("state", "disabled").containsEntry("semanticMatching", false);
        assertOnlyStateIs("disabled");
    }

    @Test
    void liteModeHasNoModelAndReportsDisabled() {
        SemanticCacheStatus status = statusOf(null);

        assertThat(status.health().getDetails()).containsEntry("state", "disabled");
        assertOnlyStateIs("disabled");
    }
}
