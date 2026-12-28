package com.aether.gateway.proxy.config;

import com.aether.gateway.core.port.SessionGuardPort;
import com.aether.gateway.core.port.SessionLimitsPort;
import com.aether.gateway.proxy.web.SessionGate;
import com.aether.gateway.proxy.web.ToolArgumentsCanonicalizer;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.port.BreakerStatusUseCase;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.TokenCountUseCase;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.ModelCatalogUseCase;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.providers.BuiltInProviderAdapters;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.router.routing.GlobalTimeouts;
import com.aether.gateway.router.routing.LongestRetryAfterWait;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.router.routing.ProviderConfig;
import com.aether.gateway.observability.CostModelRepository;
import com.aether.gateway.router.policy.PolicyRepository;
import com.aether.gateway.observability.CostModelYamlParser;
import com.aether.gateway.observability.MicrometerMetricsAdapter;
import com.aether.gateway.router.RouterBreakerStatus;
import com.aether.gateway.router.RouterModelCatalog;
import com.aether.gateway.router.resilience.BreakerHintGateway;
import com.aether.gateway.router.resilience.ChainTokenCounter;
import com.aether.gateway.router.resilience.CredentialWatch;
import com.aether.gateway.router.resilience.ResilientEmbeddingRouter;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.resilience.RetryRules;
import com.aether.gateway.router.routing.RoutingPolicyRepository;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import com.aether.gateway.proxy.eval.LoopbackEvaluationTarget;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.context.annotation.Bean;
import io.micrometer.tracing.Tracer;
import java.time.Clock;
import com.aether.gateway.core.domain.BudgetAlertPolicy;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.BudgetAlertDedupePort;
import com.aether.gateway.core.port.BudgetAlertNotifierPort;
import com.aether.gateway.core.port.UsageQueryPort;
import com.aether.gateway.observability.alerting.BudgetForecastService;
import com.aether.gateway.observability.alerting.JdkHttpWebhookTransport;
import com.aether.gateway.observability.alerting.WebhookBudgetAlertNotifier;
import com.aether.gateway.observability.alerting.WebhookTarget;
import com.aether.gateway.core.port.GenAiTelemetryPort;
import com.aether.gateway.observability.MicrometerGenAiTelemetry;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Wiring shared by both infrastructure modes (ADR-010): routing,
 * resilience, provider adapters, metrics, cost model and CORS. Which
 * stores sit behind the quota, cache, key, prompt and request-log ports
 * is decided by {@link FullModeInfrastructureConfig} or
 * {@link LiteModeInfrastructureConfig}.
 */
@Configuration
public class GatewayConfig {

    /**
     * Issue #29: purges old shadow records in every mode (Postgres, SQLite or in memory).
     */
    @Bean
    public ShadowRecordRetentionScheduler shadowRecordRetentionScheduler(
            com.aether.gateway.core.port.ShadowRecordPort shadowRecords,
            @org.springframework.beans.factory.annotation.Value("${aether.shadow.retention-days:30}") int retentionDays) {
        return new ShadowRecordRetentionScheduler(shadowRecords, retentionDays, java.time.Clock.systemUTC());
    }

    /**
     * Issue #28: shared by the proxy, which records tiered requests, and GET /admin/costs, which reports them.
     * It starts from the totals already in the request log, so they survive a restart; a log that cannot be read
     * at startup leaves it starting from zero rather than stopping the gateway.
     */
    @Bean
    public com.aether.gateway.core.domain.tiering.TierSavingsLedger tierSavingsLedger(
            org.springframework.beans.factory.ObjectProvider<com.aether.gateway.core.port.TierSavingsQueryPort> recorded) {
        try {
            return com.aether.gateway.core.domain.tiering.TierSavingsLedger.startingFrom(
                    Optional.ofNullable(recorded.getIfUnique())
                            .map(com.aether.gateway.core.port.TierSavingsQueryPort::tierSavingsByRoute)
                            .orElse(List.of()));
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(GatewayConfig.class)
                    .warn("Could not read tier savings from the request log; GET /admin/costs starts from zero", e);
            return new com.aether.gateway.core.domain.tiering.TierSavingsLedger();
        }
    }

    /** Issue #108: shared by the proxy, which records issued receipts, and GET /admin/costs, which totals them per key. */
    @Bean
    public com.aether.gateway.core.domain.receipt.ReceiptSavingsLedger receiptSavingsLedger() {
        return new com.aether.gateway.core.domain.receipt.ReceiptSavingsLedger();
    }

    @Bean
    public Scheduler virtualThreadScheduler() {
        return Schedulers.fromExecutor(Executors.newVirtualThreadPerTaskExecutor());
    }

    @Bean
    public CircuitBreakerRegistry circuitBreakerRegistry() {
        // Modest defaults suited to the mock provider's fast failure
        // injection: few calls needed before the breaker has enough
        // signal to open (ADR-004's local-state breaker, per (provider,
        // model) per F3.1).
        var config = CircuitBreakerConfig.custom()
                .slidingWindowSize(5)
                .minimumNumberOfCalls(3)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(5))
                .permittedNumberOfCallsInHalfOpenState(2)
                .build();
        return CircuitBreakerRegistry.of(config);
    }

    @Bean
    public SessionGate sessionGate(
            SessionGuardPort sessionGuardPort,
            SessionLimitsPort sessionLimitsPort,
            MetricsPort metricsPort,
            @Value("${aether.session.tool-loop-threshold:5}") int toolLoopThreshold) {
        return new SessionGate(sessionGuardPort, sessionLimitsPort, new ToolArgumentsCanonicalizer(), metricsPort, toolLoopThreshold);
    }

    @Bean
    public BulkheadRegistry bulkheadRegistry() {
        var config = BulkheadConfig.custom()
                .maxConcurrentCalls(50)
                .build();
        return BulkheadRegistry.of(config);
    }

    @Bean
    public RetryBackoff retryBackoff() {
        // Base kept small deliberately: AC6 / the M2 exit criterion
        // requires failover to a healthy fallback within 500ms total,
        // and every retry against an already-failing provider eats into
        // that budget before the fallback is even tried.
        return new RetryBackoff(30, 2000);
    }

    // Anthropic's Messages API requires max_tokens on every request and
    // the domain ChatCompletionRequest has nowhere to carry a
    // caller-supplied one, so the adapter needs a configured default.
    @Value("${aether.providers.anthropic.default-max-tokens:4096}")
    private int anthropicDefaultMaxTokens;

    @Value("${aether.providers.anthropic.auto-cache-system-min-chars:0}")
    private int anthropicAutoCacheSystemMinChars;

    /**
     * How long a call to a provider may take, for
     * every provider and route that does not set its own in routing.yaml.
     * A value that cannot be a limit stops the gateway from starting.
     */
    @Bean
    public UpstreamTimeouts upstreamTimeouts(
            @Value("${aether.routing.timeouts.connect}") String connect,
            @Value("${aether.routing.timeouts.response}") String response,
            @Value("${aether.routing.timeouts.first-chunk}") String firstChunk,
            @Value("${aether.routing.timeouts.stream-idle}") String streamIdle,
            @Value("${aether.routing.timeouts.request}") String request,
            @Value("${aether.routing.timeouts.batch-transfer}") String batchTransfer) {
        return GlobalTimeouts.of(connect, response, firstChunk, streamIdle, request, batchTransfer);
    }

    /**
     * Issue #170 (ADR-034): every provider in routing.yaml is built by
     * the same {@link ProviderAdapterResolver} the Spring Boot starter
     * uses. {@link ProviderAdapterFactory} beans are asked first, in
     * order, then {@link BuiltInProviderAdapters}; credentials are read
     * through the {@link ProviderAdapterContext} (the real environment
     * unless a bean replaces it), never logged, never passed through
     * anything that serialises config back out (F9.2).
     */
    @Bean
    public RoutingPolicyRepository routingPolicyRepository(
            @Value("${aether.routing.config-path}") String routingConfigPath,
            @Value("${aether.security.allowed-provider-hosts:}") String allowedProviderHosts,
            @Value("${aether.routing.fail-on-missing-credentials:false}") boolean failOnMissingCredentials,
            @Value("${aether.security.allowed-routing-placeholders:}") java.util.List<String> allowedRoutingPlaceholders,
            Environment routingEnvironment,
            com.aether.gateway.core.domain.credentials.ProviderCredentialVault providerCredentialVault,
            com.aether.gateway.core.domain.credentials.ProviderKeyMappings providerKeyMappings,
            ObjectProvider<ProviderAdapterFactory> providerAdapterFactories,
            ObjectProvider<ProviderAdapterContext> providerAdapterContext,
            UpstreamTimeouts upstreamTimeouts) {
        ProviderAdapterResolver adapters = new ProviderAdapterResolver(
                providerAdapterFactories.orderedStream().toList(),
                new BuiltInProviderAdapters(new BuiltInProviderAdapters.Settings(anthropicDefaultMaxTokens, anthropicAutoCacheSystemMinChars)),
                providerAdapterContext.getIfAvailable(ProviderAdapterResolver::systemContext).withTimeouts(upstreamTimeouts),
                providerCredentialVault::reveal);
        org.slf4j.Logger routingLog = org.slf4j.LoggerFactory.getLogger(RoutingPolicyRepository.class);
        return new RoutingPolicyRepository(Path.of(routingConfigPath),
                providerConfig -> bringYourOwnKey(providerConfig, adapters, providerCredentialVault, providerKeyMappings),
                com.aether.gateway.router.routing.RoutingLoadOptions.defaults()
                        .allowing(com.aether.gateway.router.routing.AllowedProviderHosts.parse(allowedProviderHosts))
                        .checkingCredentialsWith(adapters::missingCredentials)
                        .failingOnMissingCredentials(failOnMissingCredentials)
                        .resolvingPlaceholdersWith(name -> java.util.Optional.ofNullable(routingEnvironment.getProperty(name)))
                        .allowingOnlyPlaceholders(allowedRoutingPlaceholders)
                        .reportingWarningsTo(routingLog::warn));
    }

    // Issue #115: an API key mapped to a stored credential for this
    // provider calls upstream with that credential instead of the
    // provider's own; only providers that authenticate with one API key.
    private static ProviderAdapter bringYourOwnKey(ProviderConfig providerConfig, ProviderAdapterResolver adapters,
                                                   com.aether.gateway.core.domain.credentials.ProviderCredentialVault vault,
                                                   com.aether.gateway.core.domain.credentials.ProviderKeyMappings mappings) {
        ProviderAdapter providerDefault = adapters.apply(providerConfig);
        if (!com.aether.gateway.router.routing.RoutingYamlParser.authenticatesWithApiKey(providerConfig.type())) {
            return providerDefault;
        }
        return new com.aether.gateway.router.credentials.BringYourOwnKeyProviderAdapter(providerDefault, mappings::credentialFor,
                vault::reveal, apiKey -> adapters.withApiKey(providerConfig, apiKey));
    }

    // ADR-004 / ADR-010: the cross-replica breaker hint only exists in
    // full mode; with a single lite replica there is nobody to share
    // breaker state with, and ResilientRouter treats null as "no hints".
    @Bean
    public ResilientRouter resilientRouter(
            RoutingPolicyRepository routingPolicyRepository,
            CircuitBreakerRegistry circuitBreakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryBackoff retryBackoff,
            UpstreamTimeouts upstreamTimeouts,
            @Value("${aether.routing.retry-after.max-wait:}") String maxRetryAfterWait,
            ObjectProvider<BreakerHintGateway> breakerHintGateway,
            MetricsPort metricsPort) {
        return new ResilientRouter(
                watchingCredentials(routingPolicyRepository, metricsPort),
                circuitBreakerRegistry,
                bulkheadRegistry,
                new RetryRules(retryBackoff, 1, LongestRetryAfterWait.of(maxRetryAfterWait)),
                upstreamTimeouts,
                breakerHintGateway.getIfAvailable(),
                metricsPort::recordProviderPassedOver);
    }

    private static RoutingSource watchingCredentials(RoutingSource routing, MetricsPort metricsPort) {
        return new CredentialWatch(routing, refusal -> {
            org.slf4j.LoggerFactory.getLogger(CredentialWatch.class).error(refusal.message());
            metricsPort.recordProviderAuthFailed(refusal.provider());
        });
    }

    @Bean
    public ChatCompletionUseCase chatCompletionUseCase(ResilientRouter resilientRouter) {
        return resilientRouter;
    }

    @Bean
    public ChatStreamUseCase chatStreamUseCase(ResilientRouter resilientRouter) {
        return resilientRouter;
    }

    // Same registries and limits as the chat router, so a provider's
    // breaker state and bulkhead capacity are shared across endpoints.
    @Bean
    public EmbeddingUseCase embeddingUseCase(
            RoutingPolicyRepository routingPolicyRepository,
            CircuitBreakerRegistry circuitBreakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            RetryBackoff retryBackoff,
            UpstreamTimeouts upstreamTimeouts,
            @Value("${aether.routing.retry-after.max-wait:}") String maxRetryAfterWait,
            ObjectProvider<BreakerHintGateway> breakerHintGateway,
            MetricsPort metricsPort) {
        return new ResilientEmbeddingRouter(
                watchingCredentials(routingPolicyRepository, metricsPort),
                circuitBreakerRegistry,
                bulkheadRegistry,
                new RetryRules(retryBackoff, 1, LongestRetryAfterWait.of(maxRetryAfterWait)),
                upstreamTimeouts,
                breakerHintGateway.getIfAvailable(),
                metricsPort::recordProviderPassedOver);
    }

    @Bean
    public TokenCountUseCase tokenCountUseCase(
            RoutingPolicyRepository routingPolicyRepository, CircuitBreakerRegistry circuitBreakerRegistry) {
        return new ChainTokenCounter(routingPolicyRepository, circuitBreakerRegistry);
    }

    @Bean
    public ModelCatalogUseCase modelCatalogUseCase(RoutingPolicyRepository routingPolicyRepository) {
        return new RouterModelCatalog(routingPolicyRepository);
    }

    @Bean
    public BreakerStatusUseCase breakerStatusUseCase(
            RoutingPolicyRepository routingPolicyRepository, CircuitBreakerRegistry circuitBreakerRegistry) {
        return new RouterBreakerStatus(routingPolicyRepository, circuitBreakerRegistry);
    }

    // No separate @Bean for RoutingReloadUseCase: RoutingPolicyRepository
    // itself implements it, and the routingPolicyRepository bean above
    // already satisfies that type for autowiring. A second @Bean method
    // returning the same instance creates two candidate beans of the
    // same type and breaks single-bean autowiring (RoutesController).

    @Bean
    public TokenEstimator tokenEstimator(
            @Value("${aether.quota.assumed-max-output-tokens:500}") long assumedMaxOutputTokens) {
        return new TokenEstimator(assumedMaxOutputTokens);
    }

    // Phase 08 (M5): F6.1-F6.4 observability. MeterRegistry is
    // auto-configured by spring-boot-starter-actuator +
    // micrometer-registry-prometheus (exposed at /actuator/prometheus).
    @Bean
    public MetricsPort metricsPort(MeterRegistry meterRegistry) {
        return new MicrometerMetricsAdapter(meterRegistry);
    }

    // Issue #30 (ADR-018): evaluation cases loop back through this gateway's
    // own chat endpoint; the port is only known once the server is up. The
    // same adapter is the JudgePort: judge calls take the same loopback path.
    @Bean
    public LoopbackEvaluationTarget evaluationTargetPort(
            Environment environment,
            @Value("${aether.evaluation.api-key:}") String evaluationApiKey) {
        return new LoopbackEvaluationTarget(
                () -> environment.getProperty("aether.evaluation.base-url",
                        "http://127.0.0.1:" + environment.getProperty("local.server.port", "8080")),
                evaluationApiKey);
    }

    @Bean
    public Clock gatewayClock() {
        return Clock.systemUTC();
    }

    @Bean
    public GenAiTelemetryPort genAiTelemetryPort(
            ObjectProvider<Tracer> tracer, MeterRegistry meterRegistry, Clock gatewayClock,
            @Value("${aether.telemetry.genai.capture-content:false}") boolean captureContent) {
        return new MicrometerGenAiTelemetry(tracer.getIfAvailable(() -> Tracer.NOOP), meterRegistry, gatewayClock, captureContent);
    }

    @Bean
    public BudgetAlertPolicy budgetAlertPolicy(
            @Value("${aether.budget-alerts.thresholds:50,80,100}") String thresholds,
            @Value("${aether.budget-alerts.forecast-alert:true}") boolean forecastAlert) {
        return new BudgetAlertPolicy(BudgetAlertWiring.thresholds(thresholds), forecastAlert);
    }

    @Bean
    public List<WebhookTarget> budgetAlertWebhookTargets(
            @Value("${aether.budget-alerts.webhook-urls:}") String webhookUrls,
            @Value("${aether.budget-alerts.slack-webhook-urls:}") String slackWebhookUrls) {
        return BudgetAlertWiring.targets(webhookUrls, slackWebhookUrls);
    }

    @Bean
    public BudgetAlertNotifierPort budgetAlertNotifier(
            List<WebhookTarget> budgetAlertWebhookTargets,
            @Value("${aether.budget-alerts.max-attempts:4}") int maxAttempts,
            @Value("${aether.budget-alerts.backoff:PT1S}") Duration backoff,
            @Value("${aether.budget-alerts.timeout:PT5S}") Duration timeout) {
        return new WebhookBudgetAlertNotifier(budgetAlertWebhookTargets, new JdkHttpWebhookTransport(timeout),
                BudgetAlertWiring.ssrfCheck(), maxAttempts, backoff, d -> Thread.sleep(d));
    }

    /** Issue #116: spend spikes go to the same webhooks as budget alerts, and are counted. */
    @Bean
    public com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor spendAnomalyMonitor(
            com.aether.gateway.core.port.SpendAnomalyStorePort spendAnomalyStore,
            ObjectProvider<com.aether.gateway.core.port.SpendHistoryPort> spendHistory,
            List<WebhookTarget> budgetAlertWebhookTargets,
            com.aether.gateway.core.port.MetricsPort metricsPort,
            Clock gatewayClock,
            @Value("${aether.spend-anomaly.window:PT5M}") Duration window,
            @Value("${aether.spend-anomaly.baseline:PT24H}") Duration baseline,
            @Value("${aether.budget-alerts.max-attempts:4}") int maxAttempts,
            @Value("${aether.budget-alerts.backoff:PT1S}") Duration backoff,
            @Value("${aether.budget-alerts.timeout:PT5S}") Duration timeout) {
        var webhooks = new com.aether.gateway.observability.alerting.WebhookSpendAnomalyNotifier(new WebhookBudgetAlertNotifier(
                budgetAlertWebhookTargets, new JdkHttpWebhookTransport(timeout), BudgetAlertWiring.ssrfCheck(), maxAttempts, backoff,
                d -> Thread.sleep(d)));
        com.aether.gateway.core.port.SpendAnomalyNotifierPort notifier = anomaly -> {
            metricsPort.recordSpendAnomaly(anomaly.action());
            Thread.ofVirtual().name("spend-anomaly-alert").start(() -> webhooks.deliver(anomaly));
        };
        return new com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor(spendAnomalyStore, notifier, gatewayClock, window, baseline,
                spendHistory.getIfAvailable(() -> new com.aether.gateway.core.domain.anomaly.InMemorySpendHistory(
                        com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor.fineRetention(window),
                        com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor.coarseRetention(window, baseline))));
    }

    @Bean
    public BudgetForecastService budgetForecastService(
            ApiKeyAdminPort apiKeyAdminPort, UsageQueryPort usageQueryPort, BudgetAlertDedupePort budgetAlertDedupePort,
            BudgetAlertNotifierPort budgetAlertNotifier, BudgetAlertPolicy budgetAlertPolicy, Clock gatewayClock) {
        return new BudgetForecastService(apiKeyAdminPort, usageQueryPort, budgetAlertDedupePort, budgetAlertNotifier, budgetAlertPolicy, gatewayClock);
    }

    @Bean
    public BudgetAlertScheduler budgetAlertScheduler(
            BudgetForecastService budgetForecastService, List<WebhookTarget> budgetAlertWebhookTargets,
            @Value("${aether.budget-alerts.enabled:true}") boolean enabled) {
        return new BudgetAlertScheduler(budgetForecastService, enabled && !budgetAlertWebhookTargets.isEmpty());
    }

    // Primary because the same repository also backs the costModelPort
    // bean; it is the one CostModelReloadUseCase injection should use.
    @Bean
    @Primary
    public CostModelRepository costModelRepository(@Value("${aether.cost-model.config-path}") String costModelConfigPath) {
        return new CostModelRepository(Path.of(costModelConfigPath), new CostModelYamlParser());
    }

    // Phase 10 (M7): the React operator console (PRD 9.4) runs on its
    // own origin (Vite dev server, typically localhost:5173) and calls
    // the admin API directly from the browser - real cross-origin
    // requests, which the browser blocks without an explicit CORS
    // grant. Scoped to /admin/** only, the same boundary AdminAuthFilter
    // enforces; the gateway's own /v1/* API is server-to-server and
    // needs no such grant.
    @Bean
    public CorsWebFilter corsWebFilter(@Value("${aether.admin.console-origin:http://localhost:5173}") String consoleOrigin) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(List.of(consoleOrigin));
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Content-Type", "X-Aether-Admin-Key"));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/admin/**", config);
        return new CorsWebFilter(source);
    }

    /** ADR-010: {@code GET /actuator/info} says which infrastructure mode this process is running in. */
    @Bean
    public InfoContributor aetherModeInfoContributor(@Value("${aether.mode:full}") String mode) {
        return builder -> builder.withDetail("aether", Map.of("mode", mode));
    }

    /** Issue #32: policies.yaml, hot-reloaded via POST /admin/policies/reload; a missing file means no rules. */
    @Bean
    public PolicyRepository policyRepository(@Value("${aether.policies.config-path:policies.yaml}") String policiesConfigPath) {
        return new PolicyRepository(Path.of(policiesConfigPath));
    }

    @Bean
    public CostModelPort costModelPort(CostModelRepository costModelRepository) {
        return costModelRepository;
    }
}
