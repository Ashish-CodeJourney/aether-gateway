package com.aether.gateway.starter;

import com.aether.gateway.cache.inmemory.InMemoryExactMatchCache;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.cost.CostEstimator;
import com.aether.gateway.core.domain.credentials.MasterKeyring;
import com.aether.gateway.core.domain.credentials.ProviderCredentialVault;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.core.port.ProviderCredentialStorePort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.observability.BuiltInPrices;
import com.aether.gateway.observability.CostModelRepository;
import com.aether.gateway.observability.CostModelYamlParser;
import com.aether.gateway.observability.inmemory.InMemoryRequestLog;
import com.aether.gateway.quota.inmemory.InMemoryQuotaAdapter;
import com.aether.gateway.router.resilience.CredentialWatch;
import com.aether.gateway.router.resilience.ResilientEmbeddingRouter;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.resilience.RetryRules;
import com.aether.gateway.router.routing.ResilienceSettings;
import com.aether.gateway.router.routing.AllowedProviderHosts;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.router.routing.RoutingLoadOptions;
import com.aether.gateway.router.routing.RoutingPolicyRepository;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;

import java.time.InstantSource;
import java.util.Optional;

@AutoConfiguration
@EnableConfigurationProperties(AetherProperties.class)
public class AetherAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public InstantSource aetherClock() {
        return InstantSource.system();
    }

    @Bean
    @ConditionalOnMissingBean
    public CircuitBreakerRegistry aetherCircuitBreakerRegistry(AetherProperties properties) {
        return properties.routing().resilience().circuitBreakers();
    }

    @Bean
    @ConditionalOnMissingBean
    public BulkheadRegistry aetherBulkheadRegistry(AetherProperties properties) {
        return properties.routing().resilience().bulkheads();
    }

    @Bean
    @ConditionalOnMissingBean
    public RetryBackoff aetherRetryBackoff(AetherProperties properties) {
        return properties.routing().resilience().backoff();
    }

    @Bean
    @ConditionalOnMissingBean
    public ProviderCredentialStorePort aetherProviderCredentialStore() {
        return new InMemoryCredentialStore();
    }

    @Bean
    @ConditionalOnMissingBean
    public ProviderCredentialVault aetherProviderCredentialVault(
            AetherProperties properties, ProviderCredentialStorePort store, InstantSource clock) {
        AetherProperties.Credentials credentials = properties.credentials();
        return new ProviderCredentialVault(store,
                MasterKeyring.cipher(credentials.masterKey(), credentials.masterKeyId(), credentials.retiredMasterKeys()),
                clock, credentials.cacheTtl());
    }

    @Bean
    @Lazy
    @ConditionalOnMissingBean
    public RoutingPolicyRepository aetherRoutingPolicyRepository(
            AetherProperties properties, ResourceLoader resourceLoader, ProviderCredentialVault vault,
            ObjectProvider<ProviderAdapterFactory> providerAdapterFactories,
            ObjectProvider<ProviderAdapterContext> providerAdapterContext, Environment environment) {
        ProviderAdapterResolver adapters = ProviderAdapters.resolver(properties.providers().anthropic(),
                providerAdapterFactories.orderedStream().toList(),
                providerAdapterContext.getIfAvailable(ProviderAdapterResolver::systemContext)
                        .withTimeouts(properties.routing().timeouts().limits()),
                vault::reveal);
        Log log = LogFactory.getLog(RoutingPolicyRepository.class);
        return new RoutingPolicyRepository(
                ResourcePaths.resolve(resourceLoader, properties.routing().location()),
                adapters,
                RoutingLoadOptions.defaults()
                        .allowing(AllowedProviderHosts.of(properties.security().allowedProviderHosts()))
                        .checkingCredentialsWith(adapters::missingCredentials)
                        .failingOnMissingCredentials(properties.routing().failOnMissingCredentials())
                        .resolvingPlaceholdersWith(name -> Optional.ofNullable(environment.getProperty(name)))
                        .allowingOnlyPlaceholders(properties.security().allowedRoutingPlaceholders())
                        .reportingWarningsTo(log::warn));
    }

    // Not a ChatCompletionUseCase, ChatStreamUseCase or EmbeddingUseCase
    // itself, so an application's own bean of one of those types is the
    // only candidate for it (#195). Lazy, with the routing repository, so
    // an application that replaces all three never reads routing.yaml.
    @Bean
    @Lazy
    @ConditionalOnMissingBean
    public AetherRouter aetherRouter(
            AetherProperties properties, RoutingPolicyRepository routing, CircuitBreakerRegistry breakers,
            BulkheadRegistry bulkheads, RetryBackoff backoff) {
        UpstreamTimeouts limits = properties.routing().timeouts().limits();
        ResilienceSettings resilience = properties.routing().resilience();
        RetryRules rules = new RetryRules(backoff, resilience.retriesPerProvider(), resilience.maxRetryAfterWait());
        Log log = LogFactory.getLog(CredentialWatch.class);
        RoutingSource watched = new CredentialWatch(routing, refusal -> log.error(refusal.message()));
        return new AetherRouter(
                new ResilientRouter(watched, breakers, bulkheads, rules, limits, null),
                new ResilientEmbeddingRouter(watched, breakers, bulkheads, rules, limits, null));
    }

    @Bean
    @ConditionalOnMissingBean
    public ChatCompletionUseCase aetherChatCompletionUseCase(AetherRouter router) {
        return router.chatCompletion();
    }

    @Bean
    @ConditionalOnMissingBean
    public ChatStreamUseCase aetherChatStreamUseCase(AetherRouter router) {
        return router.chatStream();
    }

    @Bean
    @ConditionalOnMissingBean
    public EmbeddingUseCase aetherEmbeddingUseCase(AetherRouter router) {
        return router.embedding();
    }

    @Bean
    @ConditionalOnMissingBean
    public CachePort aetherCache(AetherProperties properties, InstantSource clock) {
        return new InMemoryExactMatchCache(properties.cache().maxEntries(), properties.cache().maxBytes(), clock);
    }

    @Bean
    @ConditionalOnMissingBean
    public QuotaPort aetherQuota(InstantSource clock) {
        return new InMemoryQuotaAdapter(clock);
    }

    @Bean
    @ConditionalOnMissingBean
    public RequestLogPort aetherRequestLog() {
        return new InMemoryRequestLog(10_000);
    }

    /** The prices the gateway ships, with the application's own file, when it names one, taking precedence. */
    @Bean
    @ConditionalOnMissingBean
    public CostModelPort aetherCostModel(AetherProperties properties, ResourceLoader resourceLoader) {
        CostModelPort builtIn = new BuiltInPrices();
        String location = properties.costModel().location();
        return location == null || location.isBlank()
                ? builtIn
                : new CostModelRepository(ResourcePaths.resolve(resourceLoader, location), new CostModelYamlParser()).withFallback(builtIn);
    }

    /** An application with several price lists says which one prices its answers: by a primary one, or by its own estimator. */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnSingleCandidate(CostModelPort.class)
    public CostEstimator aetherCostEstimator(CostModelPort prices) {
        return new CostEstimator(prices);
    }
}
