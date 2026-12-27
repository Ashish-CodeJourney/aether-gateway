package com.aether.gateway.proxy.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.aether.gateway.cache.CacheAdapter;
import com.aether.gateway.cache.ManagedEmbeddingModel;
import com.aether.gateway.cache.ManagedEmbeddingModel.State;
import com.aether.gateway.core.port.CachePort;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Issue #217: how full mode holds its embedding model. Beans are left
 * lazy so only the cache's own wiring is built, with no database or Redis.
 * A model directory without the files stands in for a model that cannot
 * be fetched: it fails at once and touches no network.
 */
class SemanticCacheWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()))
            .withInitializer(context -> context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
            .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
            .withBean(JdbcClient.class, () -> mock(JdbcClient.class))
            .withUserConfiguration(FullModeInfrastructureConfig.class)
            .withPropertyValues("aether.cache.semantic.retry-backoff=PT1H");

    @Test
    void aModelThatCannotBeLoadedDoesNotStopTheCacheFromBeingBuilt(@TempDir Path emptyDirectory) {
        runner.withPropertyValues("aether.cache.embedding.model-dir=" + emptyDirectory).run(context -> {
            ManagedEmbeddingModel model = context.getBean(ManagedEmbeddingModel.class);

            assertThat(model.status().state()).isEqualTo(State.UNAVAILABLE);
            assertThat(model.status().cause()).contains(emptyDirectory.resolve("tokenizer.json").toString());
            assertThat(context.getBean(CachePort.class)).isInstanceOf(CacheAdapter.class);
        });
    }

    @Test
    void whenTheSemanticCacheIsRequiredAModelThatCannotBeLoadedStopsTheStart(@TempDir Path emptyDirectory) {
        runner.withPropertyValues(
                        "aether.cache.embedding.model-dir=" + emptyDirectory,
                        "aether.cache.semantic.required=true")
                .run(context -> assertThatThrownBy(() -> context.getBean(CachePort.class))
                        .hasRootCauseInstanceOf(IOException.class)
                        .hasStackTraceContaining("aether.cache.semantic.required is true")
                        .hasStackTraceContaining(emptyDirectory.resolve("tokenizer.json").toString()));
    }

    @Test
    void withTheSemanticCacheDisabledTheModelIsNotLoadedEvenWhenRequired(@TempDir Path emptyDirectory) {
        runner.withPropertyValues(
                        "aether.cache.embedding.model-dir=" + emptyDirectory,
                        "aether.cache.semantic.enabled=false",
                        "aether.cache.semantic.required=true")
                .run(context -> {
                    ManagedEmbeddingModel model = context.getBean(ManagedEmbeddingModel.class);

                    assertThat(model.status()).isEqualTo(new ManagedEmbeddingModel.Status(State.DISABLED, ""));
                    assertThat(context.getBean(CachePort.class)).isInstanceOf(CacheAdapter.class);
                });
    }

    @Test
    void filesThatAreNotThePinnedModelAreRefused(@TempDir Path directory) throws IOException {
        Files.writeString(directory.resolve("tokenizer.json"), "{}");
        Files.writeString(directory.resolve("model.onnx"), "not the model");
        // Files written a moment ago could still be arriving; these have been there a while.
        FileTime anHourAgo = FileTime.from(Instant.now().minus(Duration.ofHours(1)));
        Files.setLastModifiedTime(directory.resolve("tokenizer.json"), anHourAgo);
        Files.setLastModifiedTime(directory.resolve("model.onnx"), anHourAgo);

        runner.withPropertyValues("aether.cache.embedding.model-dir=" + directory).run(context -> {
            ManagedEmbeddingModel model = context.getBean(ManagedEmbeddingModel.class);

            assertThat(model.status().state()).isEqualTo(State.REFUSED);
            assertThat(model.status().cause()).contains("tokenizer.json").contains("SHA-256");
        });
    }

    @Test
    void aLocalDirectoryIsUsedInsteadOfAnyMirror(@TempDir Path emptyDirectory) {
        runner.withPropertyValues(
                        "aether.cache.embedding.model-dir=" + emptyDirectory,
                        "aether.cache.embedding.mirror-url=http://192.0.2.1:81/models")
                .run(context -> assertThat(context.getBean(ManagedEmbeddingModel.class).status().cause())
                        .as("the directory was read; the unroutable mirror was never asked")
                        .contains(emptyDirectory.toString())
                        .doesNotContain("192.0.2.1"));
    }
}
