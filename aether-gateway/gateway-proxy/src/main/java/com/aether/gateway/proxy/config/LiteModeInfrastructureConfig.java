package com.aether.gateway.proxy.config;

import com.aether.gateway.cache.inmemory.InMemoryExactMatchCache;
import com.aether.gateway.cache.sqlite.SqliteExactMatchCache;
import com.aether.gateway.observability.inmemory.InMemoryBatchStore;
import com.aether.gateway.observability.inmemory.InMemoryMcpToolCallLog;
import com.aether.gateway.observability.inmemory.InMemoryRequestLog;
import com.aether.gateway.observability.sqlite.SqliteBatchStore;
import com.aether.gateway.observability.sqlite.SqliteMcpToolCallLog;
import com.aether.gateway.registry.inmemory.InMemoryMcpServerRegistry;
import com.aether.gateway.registry.sqlite.SqliteMcpServerRegistry;
import com.aether.gateway.observability.QueuedRequestLog;
import com.aether.gateway.observability.RequestLogQueueSettings;
import com.aether.gateway.observability.sqlite.SqliteRequestLog;
import com.aether.gateway.quota.inmemory.InMemoryApiKeyStore;
import com.aether.gateway.quota.inmemory.InMemoryIpRateLimitAdapter;
import com.aether.gateway.quota.inmemory.InMemoryQuotaAdapter;
import com.aether.gateway.quota.inmemory.InMemorySessionGuard;
import com.aether.gateway.quota.inmemory.InMemorySessionLimits;
import com.aether.gateway.quota.inmemory.InMemoryPayloadLimitsStore;
import com.aether.gateway.quota.inmemory.InMemoryBudgetAlertDedupe;
import com.aether.gateway.quota.sqlite.SqliteApiKeyStore;
import com.aether.gateway.quota.sqlite.SqliteBudgetAlertDedupe;
import com.aether.gateway.quota.sqlite.SqliteQuotaAdapter;
import com.aether.gateway.registry.inmemory.InMemoryEvaluationStore;
import com.aether.gateway.registry.inmemory.InMemoryPromptRegistry;
import com.aether.gateway.registry.sqlite.SqliteEvaluationStore;
import com.aether.gateway.registry.sqlite.SqlitePromptRegistry;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;

import java.nio.file.Path;
import java.time.InstantSource;

/**
 * ADR-010 lite mode ({@code SPRING_PROFILES_ACTIVE=lite}): the gateway
 * runs as one container with no Postgres, Redis or embedding model. The
 * stores live in process memory unless {@code AETHER_LITE_DATA_DIR} is
 * set, in which case API keys, quota usage, prompts, the request log and
 * the exact-match cache persist to one SQLite file in that directory
 * (ADR-010 addendum). Either way: one replica only - see
 * {@link LiteModeStartupReport}. There is deliberately no
 * {@code BreakerHintGateway} here (ADR-004).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "aether.mode", havingValue = "lite")
@org.springframework.context.annotation.Import(QuotaLease.class)
public class LiteModeInfrastructureConfig {

    private static final String BOOTSTRAP_KEY_NAME = "bootstrap (AETHER_LITE_BOOTSTRAP_API_KEY)";

    @Bean
    public InstantSource liteModeClock() {
        return InstantSource.system();
    }

    @Bean
    public InMemorySessionGuard inMemorySessionGuard(InstantSource liteModeClock) {
        return new InMemorySessionGuard(liteModeClock);
    }

    @Bean
    public InMemoryPayloadLimitsStore inMemoryPayloadLimitsStore() {
        return new InMemoryPayloadLimitsStore();
    }

    @Bean
    public InMemorySessionLimits inMemorySessionLimits() {
        return new InMemorySessionLimits();
    }

    @Bean
    public com.aether.gateway.core.port.McpToolCallRateLimitPort mcpToolCallRateLimitPort() {
        return new com.aether.gateway.quota.inmemory.InMemoryMcpToolCallRateLimiter();
    }

    @Bean
    public InMemoryIpRateLimitAdapter inMemoryIpRateLimitAdapter(
            InstantSource liteModeClock,
            @Value("${aether.security.anonymous-ip-rps-limit:5}") int anonymousIpRpsLimit,
            @Value("${aether.lite.max-tracked-ips:100000}") int maxTrackedIps) {
        return new InMemoryIpRateLimitAdapter(anonymousIpRpsLimit, maxTrackedIps, liteModeClock);
    }

    @Bean
    public LiteModeStartupReport liteModeStartupReport(Environment environment) {
        return new LiteModeStartupReport(environment, System.getenv());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "aether.mode", havingValue = "lite")
    @Conditional(LiteDataDirCondition.Absent.class)
    public static class InMemoryStores {

        @Bean
        public com.aether.gateway.quota.inmemory.InMemorySpendAnomalyStore inMemorySpendAnomalyStore() {
            return new com.aether.gateway.quota.inmemory.InMemorySpendAnomalyStore();
        }

        @Bean
        public com.aether.gateway.quota.inmemory.InMemoryCustomerSpend inMemoryCustomerSpend(QuotaLease lease) {
            return new com.aether.gateway.quota.inmemory.InMemoryCustomerSpend(java.time.Clock.systemUTC(), lease.duration());
        }

        @Bean
        public com.aether.gateway.quota.inmemory.InMemoryCustomerBudgetStore inMemoryCustomerBudgetStore() {
            return new com.aether.gateway.quota.inmemory.InMemoryCustomerBudgetStore();
        }

        @Bean
        public com.aether.gateway.quota.inmemory.InMemoryProviderKeyMappingStore inMemoryProviderKeyMappingStore() {
            return new com.aether.gateway.quota.inmemory.InMemoryProviderKeyMappingStore();
        }

        @Bean
        public com.aether.gateway.quota.inmemory.InMemoryIpAllowlistStore inMemoryIpAllowlistStore() {
            return new com.aether.gateway.quota.inmemory.InMemoryIpAllowlistStore();
        }

        @Bean
        public InMemoryBudgetAlertDedupe inMemoryBudgetAlertDedupe() {
            return new InMemoryBudgetAlertDedupe();
        }

        @Bean
        public InMemoryApiKeyStore inMemoryApiKeyStore(
                InstantSource liteModeClock,
                @Value("${aether.lite.bootstrap-api-key:}") String bootstrapApiKey) {
            InMemoryApiKeyStore store = new InMemoryApiKeyStore(liteModeClock);
            if (!bootstrapApiKey.isBlank()) {
                store.registerBootstrapKey(BOOTSTRAP_KEY_NAME, bootstrapApiKey);
            }
            return store;
        }

        @Bean
        public InMemoryQuotaAdapter inMemoryQuotaAdapter(InstantSource liteModeClock, QuotaLease lease) {
            return new InMemoryQuotaAdapter(liteModeClock, lease.duration());
        }

        @Bean
        public InMemoryExactMatchCache inMemoryExactMatchCache(
                InstantSource liteModeClock,
                @Value("${aether.lite.cache.max-entries:10000}") int maxEntries,
                @Value("${aether.lite.cache.max-bytes:67108864}") long maxBytes) {
            return new InMemoryExactMatchCache(maxEntries, maxBytes, liteModeClock);
        }

        @Bean
        public InMemoryPromptRegistry inMemoryPromptRegistry(InstantSource liteModeClock) {
            return new InMemoryPromptRegistry(liteModeClock);
        }

        @Bean
        public InMemoryEvaluationStore inMemoryEvaluationStore() {
            return new InMemoryEvaluationStore();
        }

        @Bean
        public InMemoryRequestLog inMemoryRequestLog(@Value("${aether.lite.request-log.capacity:10000}") int capacity) {
            return new InMemoryRequestLog(capacity);
        }

        @Bean
        public com.aether.gateway.registry.inmemory.InMemoryProviderCredentialStore inMemoryProviderCredentialStore() {
            return new com.aether.gateway.registry.inmemory.InMemoryProviderCredentialStore();
        }

        @Bean
        public InMemoryMcpServerRegistry inMemoryMcpServerRegistry() {
            return new InMemoryMcpServerRegistry();
        }

        @Bean
        public InMemoryMcpToolCallLog inMemoryMcpToolCallLog(@Value("${aether.lite.mcp-tool-calls.capacity:10000}") int capacity) {
            return new InMemoryMcpToolCallLog(capacity);
        }

        @Bean
        public com.aether.gateway.observability.inmemory.InMemoryShadowRecordStore inMemoryShadowRecordStore() {
            return new com.aether.gateway.observability.inmemory.InMemoryShadowRecordStore(10_000);
        }

        @Bean
        public InMemoryBatchStore inMemoryBatchStore() {
            return new InMemoryBatchStore();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "aether.mode", havingValue = "lite")
    @Conditional(LiteDataDirCondition.Present.class)
    public static class DurableStores {

        @Bean(destroyMethod = "close")
        public SqliteDatabase liteDatabase(@Value("${aether.lite.data-dir}") String dataDir) {
            return LiteSchema.open(Path.of(dataDir));
        }

        @Bean
        public SqliteApiKeyStore sqliteApiKeyStore(
                SqliteDatabase liteDatabase,
                InstantSource liteModeClock,
                @Value("${aether.lite.bootstrap-api-key:}") String bootstrapApiKey) {
            SqliteApiKeyStore store = new SqliteApiKeyStore(liteDatabase, liteModeClock);
            if (!bootstrapApiKey.isBlank()) {
                store.registerBootstrapKey(BOOTSTRAP_KEY_NAME, bootstrapApiKey);
            }
            return store;
        }

        @Bean
        public com.aether.gateway.quota.sqlite.SqliteSpendAnomalyStore sqliteSpendAnomalyStore(SqliteDatabase liteDatabase) {
            return new com.aether.gateway.quota.sqlite.SqliteSpendAnomalyStore(liteDatabase);
        }

        @Bean
        public com.aether.gateway.quota.inmemory.InMemoryCustomerSpend restoredCustomerSpend(SqliteDatabase liteDatabase, QuotaLease lease) {
            var spend = new com.aether.gateway.quota.inmemory.InMemoryCustomerSpend(java.time.Clock.systemUTC(), lease.duration());
            com.aether.gateway.quota.sqlite.SqliteCustomerSpendHistory.restoreInto(liteDatabase, spend, java.time.Clock.systemUTC());
            return spend;
        }

        @Bean
        public com.aether.gateway.quota.sqlite.SqliteCustomerBudgetStore sqliteCustomerBudgetStore(SqliteDatabase liteDatabase) {
            return new com.aether.gateway.quota.sqlite.SqliteCustomerBudgetStore(liteDatabase);
        }

        @Bean
        public com.aether.gateway.quota.sqlite.SqliteProviderKeyMappingStore sqliteProviderKeyMappingStore(SqliteDatabase liteDatabase) {
            return new com.aether.gateway.quota.sqlite.SqliteProviderKeyMappingStore(liteDatabase);
        }

        @Bean
        public com.aether.gateway.quota.sqlite.SqliteIpAllowlistStore sqliteIpAllowlistStore(SqliteDatabase liteDatabase) {
            return new com.aether.gateway.quota.sqlite.SqliteIpAllowlistStore(liteDatabase);
        }

        @Bean
        public SqliteBudgetAlertDedupe sqliteBudgetAlertDedupe(SqliteDatabase liteDatabase) {
            return new SqliteBudgetAlertDedupe(liteDatabase);
        }

        @Bean
        public SqliteQuotaAdapter sqliteQuotaAdapter(SqliteDatabase liteDatabase, InstantSource liteModeClock, QuotaLease lease) {
            return new SqliteQuotaAdapter(liteDatabase, liteModeClock, lease.duration());
        }

        @Bean
        public SqliteExactMatchCache sqliteExactMatchCache(
                SqliteDatabase liteDatabase,
                InstantSource liteModeClock,
                @Value("${aether.lite.cache.max-entries:10000}") int maxEntries,
                @Value("${aether.lite.cache.max-bytes:67108864}") long maxBytes) {
            return new SqliteExactMatchCache(liteDatabase, maxEntries, maxBytes, liteModeClock);
        }

        @Bean
        public SqlitePromptRegistry sqlitePromptRegistry(SqliteDatabase liteDatabase, InstantSource liteModeClock) {
            return new SqlitePromptRegistry(liteDatabase, liteModeClock);
        }

        @Bean
        public SqliteEvaluationStore sqliteEvaluationStore(SqliteDatabase liteDatabase) {
            return new SqliteEvaluationStore(liteDatabase);
        }

        @Bean
        public SqliteRequestLog sqliteRequestLog(
                SqliteDatabase liteDatabase,
                @Value("${aether.lite.request-log.capacity:10000}") int capacity) {
            return new SqliteRequestLog(liteDatabase, capacity);
        }

        /** What requests log through, so that none of them waits for the file. */
        @Bean(destroyMethod = "close")
        @Primary
        public QueuedRequestLog requestLogPort(
                SqliteRequestLog sqliteRequestLog, RequestLogQueueSettings settings, io.micrometer.core.instrument.MeterRegistry registry) {
            return new QueuedRequestLog(sqliteRequestLog, settings, registry);
        }

        @Bean
        public com.aether.gateway.registry.sqlite.SqliteProviderCredentialStore sqliteProviderCredentialStore(SqliteDatabase liteDatabase) {
            return new com.aether.gateway.registry.sqlite.SqliteProviderCredentialStore(liteDatabase);
        }

        @Bean
        public SqliteMcpServerRegistry sqliteMcpServerRegistry(SqliteDatabase liteDatabase) {
            return new SqliteMcpServerRegistry(liteDatabase);
        }

        @Bean
        public SqliteMcpToolCallLog sqliteMcpToolCallLog(SqliteDatabase liteDatabase) {
            return new SqliteMcpToolCallLog(liteDatabase);
        }

        @Bean
        public com.aether.gateway.observability.sqlite.SqliteShadowRecordStore sqliteShadowRecordStore(SqliteDatabase liteDatabase) {
            return new com.aether.gateway.observability.sqlite.SqliteShadowRecordStore(liteDatabase);
        }

        @Bean
        public SqliteBatchStore sqliteBatchStore(SqliteDatabase liteDatabase) {
            return new SqliteBatchStore(liteDatabase);
        }
    }
}
