package com.aether.gateway.proxy.config;

import com.aether.gateway.cache.sqlite.SqliteExactMatchCache;
import com.aether.gateway.core.port.BudgetAlertDedupePort;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.core.port.RequestLogQueryPort;
import com.aether.gateway.core.port.UsageQueryPort;
import com.aether.gateway.observability.QueuedRequestLog;
import com.aether.gateway.observability.RequestLogQueueSettings;
import com.aether.gateway.observability.sqlite.SqliteRequestLog;
import com.aether.gateway.quota.inmemory.InMemoryBudgetAlertDedupe;
import com.aether.gateway.quota.inmemory.InMemoryIpRateLimitAdapter;
import com.aether.gateway.quota.sqlite.SqliteApiKeyStore;
import com.aether.gateway.quota.sqlite.SqliteBudgetAlertDedupe;
import com.aether.gateway.quota.sqlite.SqliteQuotaAdapter;
import com.aether.gateway.registry.sqlite.SqlitePromptRegistry;
import com.aether.gateway.sqlite.SqliteDatabase;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ADR-010: exactly one infrastructure configuration is active, chosen by
 * {@code aether.mode}, and full mode is what you get without asking.
 * Beans are left lazy so nothing here needs a real database or Redis.
 */
class InfrastructureModeSelectionTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()))
            .withUserConfiguration(FullModeInfrastructureConfig.class, LiteModeInfrastructureConfig.class)
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withBean(RequestLogQueueSettings.class, () -> RequestLogQueueSettings.DEFAULTS);

    @Test
    void fullModeIsTheDefault() {
        runner.run(context -> assertThat(context)
                .hasSingleBean(FullModeInfrastructureConfig.class)
                .doesNotHaveBean(LiteModeInfrastructureConfig.class));
    }

    @Test
    void fullModeCanBeChosenExplicitly() {
        runner.withPropertyValues("aether.mode=full").run(context -> assertThat(context)
                .hasSingleBean(FullModeInfrastructureConfig.class)
                .doesNotHaveBean(LiteModeInfrastructureConfig.class));
    }

    @Test
    void liteModeReplacesFullMode() {
        runner.withPropertyValues("aether.mode=lite").run(context -> assertThat(context)
                .hasSingleBean(LiteModeInfrastructureConfig.class)
                .doesNotHaveBean(FullModeInfrastructureConfig.class));
    }

    @Test
    void componentScannedLiteStoreConfigurationsStayOffInFullMode(@TempDir Path dataDir) {
        new ApplicationContextRunner()
                .withInitializer(context -> context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()))
                .withUserConfiguration(LiteModeInfrastructureConfig.InMemoryStores.class, LiteModeInfrastructureConfig.DurableStores.class)
                .withPropertyValues("aether.lite.data-dir=" + dataDir)
                .run(context -> assertThat(context)
                        .doesNotHaveBean(LiteModeInfrastructureConfig.InMemoryStores.class)
                        .doesNotHaveBean(LiteModeInfrastructureConfig.DurableStores.class));
    }

    @Test
    void liteModeWithoutADataDirectoryKeepsEveryStoreInMemory() {
        runner.withPropertyValues("aether.mode=lite", "aether.lite.data-dir=").run(context -> {
            assertThat(context)
                    .hasSingleBean(LiteModeInfrastructureConfig.InMemoryStores.class)
                    .doesNotHaveBean(LiteModeInfrastructureConfig.DurableStores.class);
            assertThat(context.getBean(BudgetAlertDedupePort.class)).isInstanceOf(InMemoryBudgetAlertDedupe.class);
            assertThat(context.getBean(com.aether.gateway.core.port.BatchStorePort.class))
                    .isInstanceOf(com.aether.gateway.observability.inmemory.InMemoryBatchStore.class);
        });
    }

    @Test
    void liteModeWithADataDirectoryPersistsToSqlite(@TempDir Path dataDir) {
        runner.withPropertyValues("aether.mode=lite", "aether.lite.data-dir=" + dataDir).run(context -> {
            assertThat(context)
                    .hasSingleBean(LiteModeInfrastructureConfig.DurableStores.class)
                    .doesNotHaveBean(LiteModeInfrastructureConfig.InMemoryStores.class);
            assertThat(context.getBean(ApiKeyLookupPort.class)).isInstanceOf(SqliteApiKeyStore.class);
            assertThat(context.getBean(ApiKeyAdminPort.class)).isInstanceOf(SqliteApiKeyStore.class);
            assertThat(context.getBean(QuotaPort.class)).isInstanceOf(SqliteQuotaAdapter.class);
            assertThat(context.getBean(IpRateLimitPort.class)).isInstanceOf(InMemoryIpRateLimitAdapter.class);
            assertThat(context.getBean(CachePort.class)).isInstanceOf(SqliteExactMatchCache.class);
            assertThat(context.getBean(PromptRegistryPort.class)).isInstanceOf(SqlitePromptRegistry.class);
            assertThat(context.getBean(RequestLogPort.class)).isInstanceOf(QueuedRequestLog.class);
            assertThat(context.getBean(RequestLogQueryPort.class)).isInstanceOf(SqliteRequestLog.class);
            assertThat(context.getBean(UsageQueryPort.class)).isInstanceOf(SqliteRequestLog.class);
            assertThat(context.getBean(BudgetAlertDedupePort.class)).isInstanceOf(SqliteBudgetAlertDedupe.class);
            assertThat(context.getBean(com.aether.gateway.core.port.BatchStorePort.class))
                    .isInstanceOf(com.aether.gateway.observability.sqlite.SqliteBatchStore.class);
            assertThat(dataDir.resolve(SqliteDatabase.FILE_NAME)).exists();
        });
    }
}
