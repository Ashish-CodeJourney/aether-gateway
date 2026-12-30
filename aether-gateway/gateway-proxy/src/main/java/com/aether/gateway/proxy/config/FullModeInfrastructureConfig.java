package com.aether.gateway.proxy.config;

import com.aether.gateway.cache.CacheAdapter;
import com.aether.gateway.cache.EmbeddingModelSettings;
import com.aether.gateway.cache.ManagedEmbeddingModel;
import com.aether.gateway.cache.PgVectorCacheStore;
import com.aether.gateway.cache.RedisExactMatchStore;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.McpAccessPort;
import com.aether.gateway.core.port.McpServerRegistryPort;
import com.aether.gateway.core.port.McpToolCallLogPort;
import com.aether.gateway.core.port.BatchStorePort;
import com.aether.gateway.observability.JdbcBatchStore;
import com.aether.gateway.observability.JdbcMcpToolCallLog;
import com.aether.gateway.quota.JdbcMcpAccessRepository;
import com.aether.gateway.registry.JdbcMcpServerRegistry;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.BudgetAlertDedupePort;
import com.aether.gateway.quota.RedisBudgetAlertDedupe;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.core.port.UsageQueryPort;
import com.aether.gateway.observability.JdbcRequestLogQueryRepository;
import com.aether.gateway.observability.JdbcRequestLogWriter;
import com.aether.gateway.observability.JdbcUsageQueryRepository;
import com.aether.gateway.observability.RequestLogPartitionMaintainer;
import com.aether.gateway.quota.JdbcApiKeyAdminRepository;
import com.aether.gateway.quota.JdbcApiKeyRepository;
import com.aether.gateway.quota.JdbcPiiPolicyRepository;
import com.aether.gateway.quota.RedisConcurrencyCap;
import com.aether.gateway.quota.RedisIpRateLimitAdapter;
import com.aether.gateway.quota.RedisMonthlyBudget;
import com.aether.gateway.quota.JdbcSessionLimits;
import com.aether.gateway.quota.JdbcPayloadLimitsStore;
import com.aether.gateway.core.port.PayloadLimitsStorePort;
import com.aether.gateway.quota.RedisQuotaAdapter;
import com.aether.gateway.quota.RedisSessionGuard;
import com.aether.gateway.core.port.SessionGuardPort;
import com.aether.gateway.core.port.SessionLimitsPort;
import com.aether.gateway.quota.RedisTokenBucket;
import com.aether.gateway.registry.JdbcPromptRegistry;
import com.aether.gateway.registry.JdbcEvaluationStore;
import com.aether.gateway.core.port.EvaluationStorePort;
import com.aether.gateway.router.resilience.BreakerHintGateway;
import com.aether.gateway.router.resilience.RedisBreakerHintGateway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

/**
 * ADR-010: the default, multi-replica infrastructure - Postgres for
 * keys, prompts, the request log and the cache's durable tier, Redis for
 * quotas, the hot cache tier and breaker hints, and the in-process ONNX
 * embedding model for semantic caching. Active unless
 * {@code aether.mode} says otherwise.
 */

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "aether.mode", havingValue = "full", matchIfMissing = true)
@org.springframework.context.annotation.Import(QuotaLease.class)
public class FullModeInfrastructureConfig {

    @Bean
    public com.aether.gateway.core.port.ProviderCredentialStorePort providerCredentialStorePort(JdbcClient jdbcClient) {
        return new com.aether.gateway.registry.JdbcProviderCredentialStore(jdbcClient);
    }

    @Bean
    public McpServerRegistryPort mcpServerRegistryPort(JdbcClient jdbcClient) {
        return new JdbcMcpServerRegistry(jdbcClient);
    }

    @Bean
    public McpToolCallLogPort mcpToolCallLogPort(JdbcClient jdbcClient) {
        return new JdbcMcpToolCallLog(jdbcClient);
    }

    @Bean
    public com.aether.gateway.core.port.ShadowRecordPort shadowRecordPort(JdbcClient jdbcClient) {
        return new com.aether.gateway.observability.JdbcShadowRecordStore(jdbcClient);
    }

    @Bean
    public BatchStorePort batchStorePort(JdbcClient jdbcClient) {
        return new JdbcBatchStore(jdbcClient);
    }

    @Bean
    public McpAccessPort mcpAccessPort(JdbcClient jdbcClient) {
        return new JdbcMcpAccessRepository(jdbcClient);
    }

    @Bean
    public BreakerHintGateway breakerHintGateway(StringRedisTemplate redisTemplate) {
        return new RedisBreakerHintGateway(redisTemplate);
    }

    // Phase 06 (M3): F5 quota enforcement. gateway-router/gateway-proxy
    // only ever see QuotaPort/ApiKeyLookupPort (ADR-009's hexagonal
    // boundary); gateway-quota's Redis/JDBC specifics stay behind them.
    @Bean
    public ApiKeyLookupPort apiKeyLookupPort(JdbcClient jdbcClient) {
        return new JdbcApiKeyRepository(jdbcClient);
    }

    @Bean
    public ApiKeyAdminPort apiKeyAdminPort(JdbcClient jdbcClient) {
        return new JdbcApiKeyAdminRepository(jdbcClient);
    }

    @Bean
    public JdbcPiiPolicyRepository piiPolicyRepository(JdbcClient jdbcClient) {
        return new JdbcPiiPolicyRepository(jdbcClient);
    }

    @Bean
    public QuotaPort quotaPort(
            StringRedisTemplate redisTemplate, com.aether.gateway.core.port.MetricsPort metricsPort, QuotaLease lease) {
        return new RedisQuotaAdapter(
                new RedisTokenBucket(redisTemplate),
                new RedisConcurrencyCap(redisTemplate, lease.duration()),
                new RedisMonthlyBudget(redisTemplate),
                metricsPort::recordQuotaSettleFailure);
    }

    @Bean
    public SessionGuardPort sessionGuardPort(StringRedisTemplate redisTemplate) {
        return new RedisSessionGuard(redisTemplate);
    }

    @Bean
    public PayloadLimitsStorePort payloadLimitsStorePort(JdbcClient jdbcClient) {
        return new JdbcPayloadLimitsStore(jdbcClient);
    }

    /** Issue #116: spend windows in Redis, so every replica shares one baseline and it survives restarts. */
    @Bean
    public com.aether.gateway.core.port.SpendHistoryPort spendHistoryPort(
            StringRedisTemplate redisTemplate,
            @org.springframework.beans.factory.annotation.Value("${aether.spend-anomaly.window:PT5M}") java.time.Duration window,
            @org.springframework.beans.factory.annotation.Value("${aether.spend-anomaly.baseline:PT24H}") java.time.Duration baseline) {
        return new com.aether.gateway.quota.RedisSpendHistory(redisTemplate,
                com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor.fineRetention(window),
                com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor.coarseRetention(window, baseline),
                com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor.bucketWidth());
    }

    @Bean
    public com.aether.gateway.core.port.SpendAnomalyStorePort spendAnomalyStorePort(JdbcClient jdbcClient) {
        return new com.aether.gateway.quota.JdbcSpendAnomalyStore(jdbcClient);
    }

    @Bean
    public com.aether.gateway.core.port.ProviderKeyMappingStorePort providerKeyMappingStorePort(
            JdbcClient jdbcClient, javax.sql.DataSource dataSource) {
        return new com.aether.gateway.quota.JdbcProviderKeyMappingStore(
                jdbcClient, new org.springframework.jdbc.support.JdbcTransactionManager(dataSource));
    }

    @Bean
    public com.aether.gateway.core.port.IpAllowlistStorePort ipAllowlistStorePort(
            JdbcClient jdbcClient, javax.sql.DataSource dataSource) {
        return new com.aether.gateway.quota.JdbcIpAllowlistStore(
                jdbcClient, new org.springframework.jdbc.support.JdbcTransactionManager(dataSource));
    }

    @Bean
    public com.aether.gateway.core.port.CustomerBudgetStorePort customerBudgetStorePort(
            JdbcClient jdbcClient, javax.sql.DataSource dataSource) {
        return new com.aether.gateway.quota.JdbcCustomerBudgetStore(
                jdbcClient, new org.springframework.jdbc.support.JdbcTransactionManager(dataSource));
    }

    @Bean
    public com.aether.gateway.core.port.CustomerSpendPort customerSpendPort(StringRedisTemplate redisTemplate, QuotaLease lease) {
        return new com.aether.gateway.quota.RedisCustomerSpend(redisTemplate, lease.duration());
    }

    @Bean
    public SessionLimitsPort sessionLimitsPort(JdbcClient jdbcClient) {
        return new JdbcSessionLimits(jdbcClient);
    }

    @Bean
    public BudgetAlertDedupePort budgetAlertDedupePort(StringRedisTemplate redisTemplate) {
        return new RedisBudgetAlertDedupe(redisTemplate);
    }

    @Bean
    public com.aether.gateway.core.port.McpToolCallRateLimitPort mcpToolCallRateLimitPort(StringRedisTemplate redisTemplate) {
        return new com.aether.gateway.quota.RedisMcpToolCallRateLimiter(redisTemplate);
    }

    @Bean
    public IpRateLimitPort ipRateLimitPort(
            StringRedisTemplate redisTemplate,
            @Value("${aether.security.anonymous-ip-rps-limit:5}") int anonymousIpRpsLimit) {
        return new RedisIpRateLimitAdapter(redisTemplate, anonymousIpRpsLimit);
    }

    /**
     * F4 semantic cache, ADR-040: the embedding model is loaded here, while
     * the gateway starts, so no request ever waits for it. The official
     * images carry its files ({@code aether.cache.embedding.model-dir});
     * elsewhere they are downloaded once, pinned and checksum-verified. A
     * model that cannot be loaded leaves the gateway running with exact-match
     * caching only and is retried in the background, unless
     * {@code aether.cache.semantic.required} says to stop instead.
     */
    @Bean(destroyMethod = "close")
    public ManagedEmbeddingModel embeddingModel(
            @Value("${aether.cache.semantic.enabled:true}") boolean enabled,
            @Value("${aether.cache.semantic.required:false}") boolean required,
            @Value("${aether.cache.semantic.retry-backoff:PT30S}") Duration retryBackoff,
            @Value("${aether.cache.embedding.model-dir:}") String modelDirectory,
            @Value("${aether.cache.embedding.mirror-url:}") String mirrorUrl,
            @Value("${aether.cache.onnx-resource-cache-dir:/tmp/aether-onnx-cache}") String downloadDirectory) {
        return ManagedEmbeddingModel.start(new EmbeddingModelSettings(
                enabled,
                required,
                Optional.of(modelDirectory.strip()).filter(directory -> !directory.isEmpty()).map(Path::of),
                Optional.of(mirrorUrl.strip()).filter(url -> !url.isEmpty()).map(URI::create),
                Path.of(downloadDirectory),
                retryBackoff));
    }

    @Bean
    public CachePort cachePort(
            StringRedisTemplate redisTemplate,
            JdbcClient jdbcClient,
            ManagedEmbeddingModel embeddingModel) {
        return new CacheAdapter(
                new RedisExactMatchStore(redisTemplate),
                new PgVectorCacheStore(jdbcClient),
                embeddingModel);
    }

    // Phase 08 (M5): JdbcRequestLogWriter owns its own background thread
    // so RequestLogPort.log never blocks the caller (F6.2's core
    // correctness requirement).
    @Bean(destroyMethod = "shutdown")
    public JdbcRequestLogWriter jdbcRequestLogWriter(JdbcClient jdbcClient) {
        return new JdbcRequestLogWriter(jdbcClient);
    }

    @Bean
    public RequestLogPort requestLogPort(JdbcRequestLogWriter jdbcRequestLogWriter) {
        return jdbcRequestLogWriter;
    }

    // request_log is RANGE-partitioned with no DEFAULT partition, so
    // writes stop dead the moment the calendar runs past the last
    // partition. The maintainer keeps a rolling window open ahead of
    // now; see RequestLogPartitionScheduler for when it runs.
    @Bean
    public RequestLogPartitionMaintainer requestLogPartitionMaintainer(
            JdbcClient jdbcClient,
            @Value("${aether.request-log.partition-months-ahead}") int partitionMonthsAhead) {
        return new RequestLogPartitionMaintainer(jdbcClient, partitionMonthsAhead);
    }

    @Bean
    public RequestLogPartitionScheduler requestLogPartitionScheduler(RequestLogPartitionMaintainer maintainer) {
        return new RequestLogPartitionScheduler(maintainer);
    }

    @Bean
    public UsageQueryPort usageQueryPort(JdbcClient jdbcClient) {
        return new JdbcUsageQueryRepository(jdbcClient);
    }

    @Bean
    public JdbcRequestLogQueryRepository requestLogQueryPort(JdbcClient jdbcClient) {
        return new JdbcRequestLogQueryRepository(jdbcClient);
    }

    // Phase 10 (M7): F7.1-F7.4 prompt registry. gateway-router/gateway-proxy
    // only ever see PromptRegistryPort; gateway-registry's JDBC specifics
    // stay behind it, same boundary discipline as QuotaPort/CachePort above.
    @Bean
    public PromptRegistryPort promptRegistryPort(JdbcClient jdbcClient) {
        return new JdbcPromptRegistry(jdbcClient);
    }

    // Issue #30: evaluation suites and runs (V17).
    @Bean
    public EvaluationStorePort evaluationStorePort(JdbcClient jdbcClient) {
        return new JdbcEvaluationStore(jdbcClient);
    }
}
