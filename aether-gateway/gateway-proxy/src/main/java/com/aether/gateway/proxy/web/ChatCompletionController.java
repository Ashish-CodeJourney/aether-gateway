package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.EndedBy;
import com.aether.gateway.core.domain.PayloadOutcome;
import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.CacheMatching;
import com.aether.gateway.core.domain.CacheThresholdGate;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.CostCalculator;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.PromptNotFoundException;
import com.aether.gateway.core.domain.PromptReference;
import com.aether.gateway.core.domain.CacheTemplate;
import com.aether.gateway.core.domain.PromptTemplateRenderer;
import com.aether.gateway.core.domain.PromptVariableValidationException;
import com.aether.gateway.core.domain.PromptVersion;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.InvalidAttributionException;
import com.aether.gateway.core.domain.RequestAttribution;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RequestMetrics;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.cache.SemanticCacheJudge;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.RunLimits;
import com.aether.gateway.core.domain.SessionId;
import com.aether.gateway.core.domain.SessionTotals;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.ToolsNotSupportedException;
import com.aether.gateway.core.domain.experiment.AbArm;
import com.aether.gateway.core.domain.experiment.AbAssigner;
import com.aether.gateway.core.domain.experiment.ShadowMirror;
import com.aether.gateway.core.domain.experiment.ShadowPolicy;
import com.aether.gateway.core.domain.tiering.Tier;
import com.aether.gateway.core.domain.tiering.TierDecision;
import com.aether.gateway.core.domain.tiering.TierPolicy;
import com.aether.gateway.core.domain.tiering.TierSavings;
import com.aether.gateway.core.domain.tiering.TierSavingsLedger;
import com.aether.gateway.core.domain.tiering.TierSelector;
import com.aether.gateway.core.domain.AttachmentLimit;
import com.aether.gateway.core.domain.AttachmentsTooLargeException;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.injection.HeuristicInjectionDetector;
import com.aether.gateway.core.domain.injection.InjectionMode;
import com.aether.gateway.core.domain.injection.ToolResultScreener;
import com.aether.gateway.core.domain.injection.ToolResultScreening;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.core.domain.canary.Canary;
import com.aether.gateway.core.domain.canary.CanaryMode;
import com.aether.gateway.core.domain.optimise.OptimisationSettings;
import com.aether.gateway.core.domain.optimise.OptimisedRequest;
import com.aether.gateway.core.domain.optimise.PromptOptimiser;
import com.aether.gateway.core.domain.receipt.OptimizationsApplied;
import com.aether.gateway.core.domain.receipt.Receipt;
import com.aether.gateway.core.port.PromptInjectionDetectorPort;
import com.aether.gateway.core.domain.policy.PolicyDecision;
import com.aether.gateway.core.domain.policy.PolicyRequest;
import com.aether.gateway.core.port.PolicyPort;
import com.aether.gateway.core.port.ToolResultPolicyLookupPort;
import com.aether.gateway.core.domain.pii.PiiScreening;
import com.aether.gateway.core.domain.pii.PiiShield;
import com.aether.gateway.core.domain.pii.PiiVault;
import com.aether.gateway.core.domain.audit.RequestContent;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.AuditExportPort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.PayloadLimitsPort;
import com.aether.gateway.core.port.GenAiTelemetryPort;
import com.aether.gateway.core.domain.GenAiOperation;
import com.aether.gateway.core.port.PiiPolicyLookupPort;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.router.routing.RoutingSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import reactor.core.scheduler.Scheduler;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Objects;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * ADR-002 addendum: the non-streaming path is business-logic-simple
 * (blocking JDBC/HTTP/Redis calls under the hood, from Phase 05
 * onward), but still runs on the single WebFlux/Netty server. Blocking
 * use-case, quota, and cache calls are dispatched onto a virtual-thread
 * scheduler so they never block an event-loop thread. The streaming
 * path (Phase 04/M1) stays on native Flux end to end so client-disconnect
 * cancellation propagates all the way to the upstream provider call
 * automatically (F1.4).
 *
 * <p>Both branches return {@code Mono<ResponseEntity<Object>>}: for the
 * non-streaming branch the body is a plain DTO, for the streaming branch
 * the body is a {@code Flux<ServerSentEvent<String>>}, resolved by
 * Spring's {@code ResponseEntityResultHandler} at the actual runtime
 * type. (An earlier attempt using {@code Mono<ServerResponse>} on this
 * {@code @RestController} failed: WebFlux's default result-handler chain
 * does not register a handler for that combination without a
 * RouterFunction bean present, and falls through to view resolution,
 * throwing "Could not resolve view with name ...". ResponseEntity is the
 * well-supported path for annotated controllers.)
 */
@RestController
public class ChatCompletionController {

    private static final Logger log = LoggerFactory.getLogger(ChatCompletionController.class);
    private final UnpricedModels unpricedModels;
    private static final String QUOTA_REMAINING_HEADER = "X-Aether-Quota-Remaining";
    private static final String CACHE_HEADER = "X-Aether-Cache";
    private static final String SIMILARITY_HEADER = "X-Aether-Similarity";
    private static final String PROVIDER_HEADER = "X-Aether-Provider";
    private static final String ATTEMPTS_HEADER = "X-Aether-Attempts";
    /** The request log's status of a request that its client, or the gateway when it stops, ended before its answer. */
    private static final String CANCELLED = "CANCELLED";
    /** The attempts of an answer no provider was called for. */
    private static final int NOTHING_CALLED = 0;
    private static final String FAILOVER_CHAIN_HEADER = "X-Aether-Failover-Chain";
    private static final String COST_HEADER = "X-Aether-Cost-USD";
    private static final String TIER_SAVINGS_HEADER = "X-Aether-Tier-Savings-USD";
    private static final String PROVIDER_CACHE_READ_HEADER = "X-Aether-Provider-Cache-Read-Tokens";
    private static final String PROVIDER_CACHE_WRITE_HEADER = "X-Aether-Provider-Cache-Write-Tokens";
    private static final String SESSION_COST_HEADER = "X-Aether-Session-Cost-USD";
    private static final String RUN_BUDGET_HEADER = "X-Aether-Run-Budget-USD";
    private static final String RUN_MAX_STEPS_HEADER = "X-Aether-Run-Max-Steps";
    private static final String RUN_BUDGET_REMAINING_HEADER = "X-Aether-Run-Budget-Remaining-USD";
    private static final String RUN_STEPS_REMAINING_HEADER = "X-Aether-Run-Steps-Remaining";
    private static final String TIER_HEADER = "X-Aether-Tier";
    private static final String TIER_CLASSIFIED_HEADER = "X-Aether-Tier-Classified";
    private static final String SHADOW_KEY_TAG = "shadow";
    private static final String AB_ARM_HEADER = "X-Aether-AB-Arm";
    private static final String TRIMMED_BYTES_HEADER = "X-Aether-Trimmed-Bytes";
    private static final String TOOL_RESULT_FLAGGED_HEADER = "X-Aether-Tool-Result-Flagged";
    private static final String TOOL_RESULT_STRIPPED_HEADER = "X-Aether-Tool-Result-Stripped";
    private static final String POLICY_RULE_HEADER = "X-Aether-Policy-Rule";
    private static final String POLICY_DRY_RUN_HEADER = "X-Aether-Policy-Dry-Run";
    private static final String POLICY_FORCED_HEADER = "X-Aether-Policy-Forced";
    private static final String OPTIMISATIONS_HEADER = "X-Aether-Optimisations";
    private static final String CANARY_LEAK_HEADER = "X-Aether-Canary-Leak";
    private static final String RECEIPT_HEADER = "X-Aether-Receipt";
    private static final String CACHE_VERIFY_MS_HEADER = "X-Aether-Cache-Verify-Ms";
    private static final String CACHE_VERIFY_COST_HEADER = "X-Aether-Cache-Verify-Cost-USD";
    private static final Usage NO_USAGE = Usage.of(0, 0);
    private static final ProviderResponse GIVEN_UP_BEFORE_ANY_CALL = new ProviderResponse.ProviderError(
            ExchangeEnd.REQUEST_CANCELLED, "The request was cancelled before a provider was called", 499, false, NOTHING_CALLED, List.of(), NOTHING_CALLED);
    private static final StreamAttribution UNATTRIBUTED_STREAM = new StreamAttribution(null, 1, List.of());
    private static final StreamAttribution NOTHING_TRIED = new StreamAttribution(null, NOTHING_CALLED, List.of());
    private static final String ANONYMOUS_NAMESPACE = "anonymous";
    // Phase 08 (M5): request_log.api_key_id is NOT NULL; this is the
    // well-known, disabled placeholder row seeded by
    // db/migrations/V5__anonymous_api_key.sql for exactly this purpose.
    private static final UUID ANONYMOUS_API_KEY_ID = UUID.fromString("00000000-0000-0000-0000-000000000000");
    private static final Duration STREAM_REPLAY_WORD_DELAY = Duration.ofMillis(25);

    private final ChatCompletionUseCase chatCompletionUseCase;
    private final ChatStreamUseCase chatStreamUseCase;
    private final ApiKeyLookupPort apiKeyLookupPort;
    private QuotaHolds quotaHolds;
    private final IpRateLimitPort ipRateLimitPort;
    private final TokenEstimator tokenEstimator;
    private final CachePort cachePort;
    private final RoutingSource routingSource;
    private final MetricsPort metricsPort;
    private final RequestLogPort requestLogPort;
    private final CostModelPort costModelPort;
    private final PromptRegistryPort promptRegistryPort;
    private final PiiPolicyLookupPort piiPolicyLookupPort;
    private final ChatCompletionDtoMapper mapper;
    private final Scheduler virtualThreadScheduler;
    private final boolean allowAnonymous;
    private final double defaultCacheThreshold;
    private final SessionGate sessionGate;
    private final GenAiTelemetryPort genAiTelemetry;
    private final AuditExportPort auditExport;
    private final PayloadLimitsPort payloadLimitsPort;
    private PolicyPort policies = PolicyPort.NONE;
    private TierSavingsLedger tierSavingsLedger = new TierSavingsLedger();
    private final PromptOptimiser optimiser = new PromptOptimiser(new JsonToolSchemaCompactor());
    private AttachmentLimit attachmentLimit = new AttachmentLimit(AttachmentLimit.DEFAULT_MAX_BYTES);
    private ToolResultPolicyLookupPort toolResultPolicy = ToolResultPolicyLookupPort.OFF;
    private PromptInjectionDetectorPort injectionDetector = new HeuristicInjectionDetector();
    private ReceiptIssuer receipts = ReceiptIssuer.OFF;

    public ChatCompletionController(
            ChatCompletionUseCase chatCompletionUseCase,
            ChatStreamUseCase chatStreamUseCase,
            ApiKeyLookupPort apiKeyLookupPort,
            QuotaPort quotaPort,
            IpRateLimitPort ipRateLimitPort,
            TokenEstimator tokenEstimator,
            CachePort cachePort,
            RoutingSource routingSource,
            MetricsPort metricsPort,
            RequestLogPort requestLogPort,
            CostModelPort costModelPort,
            PromptRegistryPort promptRegistryPort,
            PiiPolicyLookupPort piiPolicyLookupPort,
            ChatCompletionDtoMapper mapper,
            Scheduler virtualThreadScheduler,
            boolean allowAnonymous,
            double defaultCacheThreshold,
            SessionGate sessionGate) {
        this(chatCompletionUseCase, chatStreamUseCase, apiKeyLookupPort, quotaPort, ipRateLimitPort, tokenEstimator,
                cachePort, routingSource, metricsPort, requestLogPort, costModelPort, promptRegistryPort, piiPolicyLookupPort, mapper,
                virtualThreadScheduler, allowAnonymous, defaultCacheThreshold, sessionGate, GenAiTelemetryPort.NOOP);
    }

    public ChatCompletionController(
            ChatCompletionUseCase chatCompletionUseCase,
            ChatStreamUseCase chatStreamUseCase,
            ApiKeyLookupPort apiKeyLookupPort,
            QuotaPort quotaPort,
            IpRateLimitPort ipRateLimitPort,
            TokenEstimator tokenEstimator,
            CachePort cachePort,
            RoutingSource routingSource,
            MetricsPort metricsPort,
            RequestLogPort requestLogPort,
            CostModelPort costModelPort,
            PromptRegistryPort promptRegistryPort,
            PiiPolicyLookupPort piiPolicyLookupPort,
            ChatCompletionDtoMapper mapper,
            Scheduler virtualThreadScheduler,
            boolean allowAnonymous,
            double defaultCacheThreshold,
            SessionGate sessionGate,
            GenAiTelemetryPort genAiTelemetry) {
        this(chatCompletionUseCase, chatStreamUseCase, apiKeyLookupPort, quotaPort, ipRateLimitPort, tokenEstimator,
                cachePort, routingSource, metricsPort, requestLogPort, costModelPort, promptRegistryPort, piiPolicyLookupPort, mapper,
                virtualThreadScheduler, allowAnonymous, defaultCacheThreshold, sessionGate, genAiTelemetry, AuditExportPort.NOOP);
    }

    public ChatCompletionController(
            ChatCompletionUseCase chatCompletionUseCase,
            ChatStreamUseCase chatStreamUseCase,
            ApiKeyLookupPort apiKeyLookupPort,
            QuotaPort quotaPort,
            IpRateLimitPort ipRateLimitPort,
            TokenEstimator tokenEstimator,
            CachePort cachePort,
            RoutingSource routingSource,
            MetricsPort metricsPort,
            RequestLogPort requestLogPort,
            CostModelPort costModelPort,
            PromptRegistryPort promptRegistryPort,
            PiiPolicyLookupPort piiPolicyLookupPort,
            ChatCompletionDtoMapper mapper,
            Scheduler virtualThreadScheduler,
            boolean allowAnonymous,
            double defaultCacheThreshold,
            SessionGate sessionGate,
            GenAiTelemetryPort genAiTelemetry,
            AuditExportPort auditExport) {
        this(chatCompletionUseCase, chatStreamUseCase, apiKeyLookupPort, quotaPort, ipRateLimitPort, tokenEstimator,
                cachePort, routingSource, metricsPort, requestLogPort, costModelPort, promptRegistryPort, piiPolicyLookupPort, mapper,
                virtualThreadScheduler, allowAnonymous, defaultCacheThreshold, sessionGate, genAiTelemetry, auditExport, PayloadLimitsPort.NONE);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ChatCompletionController(
            ChatCompletionUseCase chatCompletionUseCase,
            ChatStreamUseCase chatStreamUseCase,
            ApiKeyLookupPort apiKeyLookupPort,
            QuotaPort quotaPort,
            IpRateLimitPort ipRateLimitPort,
            TokenEstimator tokenEstimator,
            CachePort cachePort,
            RoutingSource routingSource,
            MetricsPort metricsPort,
            RequestLogPort requestLogPort,
            CostModelPort costModelPort,
            PromptRegistryPort promptRegistryPort,
            PiiPolicyLookupPort piiPolicyLookupPort,
            ChatCompletionDtoMapper mapper,
            Scheduler virtualThreadScheduler,
            @Value("${aether.security.allow-anonymous:false}") boolean allowAnonymous,
            @Value("${aether.cache.default-threshold:0.94}") double defaultCacheThreshold,
            SessionGate sessionGate,
            GenAiTelemetryPort genAiTelemetry,
            AuditExportPort auditExport,
            PayloadLimitsPort payloadLimitsPort) {
        this.payloadLimitsPort = payloadLimitsPort;
        this.genAiTelemetry = genAiTelemetry;
        this.auditExport = auditExport;
        this.chatCompletionUseCase = chatCompletionUseCase;
        this.chatStreamUseCase = chatStreamUseCase;
        this.apiKeyLookupPort = apiKeyLookupPort;
        this.quotaHolds = new QuotaHolds(quotaPort, metricsPort::recordQuotaSettleFailure);
        this.ipRateLimitPort = ipRateLimitPort;
        this.tokenEstimator = tokenEstimator;
        this.cachePort = cachePort;
        this.routingSource = routingSource;
        this.metricsPort = metricsPort;
        this.unpricedModels = new UnpricedModels(metricsPort);
        this.requestLogPort = requestLogPort;
        this.costModelPort = costModelPort;
        this.promptRegistryPort = promptRegistryPort;
        this.piiPolicyLookupPort = piiPolicyLookupPort;
        this.mapper = mapper;
        this.virtualThreadScheduler = virtualThreadScheduler;
        this.allowAnonymous = allowAnonymous;
        this.defaultCacheThreshold = defaultCacheThreshold;
        this.sessionGate = sessionGate;
    }

    /** The gateway's one register of reservations, which a shutdown gives back. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setQuotaHolds(QuotaHolds quotaHolds) {
        this.quotaHolds = quotaHolds;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setAttachmentLimit(@Value("${aether.attachments.max-bytes:" + AttachmentLimit.DEFAULT_MAX_BYTES + "}") long maxBytes) {
        setAttachmentLimit(new AttachmentLimit(maxBytes));
    }

    public void setAttachmentLimit(AttachmentLimit limit) {
        this.attachmentLimit = limit;
    }

    private ShadowMirror shadowMirror;

    /** Issue #29: shadow mirroring needs somewhere to keep its records; without a store, shadow blocks are ignored. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setShadowRecords(com.aether.gateway.core.port.ShadowRecordPort store) {
        setShadowMirroring(store, java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor(), java.time.Clock.systemUTC());
    }

    public void setShadowMirroring(com.aether.gateway.core.port.ShadowRecordPort store, java.util.concurrent.Executor executor, java.time.Clock clock) {
        this.shadowMirror = new ShadowMirror(store, this::callShadowRoute, executor, clock, new ShadowMirror.Metrics() {
            @Override
            public void outcome(String route, String outcome) {
                metricsPort.recordShadow(route, outcome);
            }

            @Override
            public void cost(String route, BigDecimal costUsd) {
                metricsPort.recordShadowCost(route, costUsd.doubleValue());
            }
        });
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTierSavingsLedger(TierSavingsLedger ledger) {
        this.tierSavingsLedger = ledger;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPolicies(PolicyPort policies) {
        this.policies = policies;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setToolResultScreening(ToolResultPolicyLookupPort policy, PromptInjectionDetectorPort detector) {
        this.toolResultPolicy = policy;
        this.injectionDetector = detector;
    }


    private com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor spendAnomalyMonitor;

    /** Issue #116: optional; without it no key is ever paused for a spend spike. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSpendAnomalyMonitor(com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor spendAnomalyMonitor) {
        this.spendAnomalyMonitor = spendAnomalyMonitor;
    }

    private com.aether.gateway.core.port.IpAllowlistStorePort ipAllowlist = com.aether.gateway.core.port.IpAllowlistStorePort.EMPTY;
    private ClientIpResolver clientIpResolver = new ClientIpResolver(List.of());

    private com.aether.gateway.core.port.CustomerBudgetStorePort customerBudgetStore = com.aether.gateway.core.port.CustomerBudgetStorePort.EMPTY;
    private com.aether.gateway.core.port.CustomerSpendPort customerSpend = com.aether.gateway.core.port.CustomerSpendPort.UNLIMITED;
    private CustomerBudgetGate customerBudgets = CustomerBudgetGate.NONE;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCustomerBudgetStore(com.aether.gateway.core.port.CustomerBudgetStorePort store) {
        this.customerBudgetStore = store;
        this.customerBudgets = new CustomerBudgetGate(customerBudgetStore, customerSpend);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCustomerSpend(com.aether.gateway.core.port.CustomerSpendPort spend) {
        this.customerSpend = spend;
        this.customerBudgets = new CustomerBudgetGate(customerBudgetStore, customerSpend);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setIpAllowlist(com.aether.gateway.core.port.IpAllowlistStorePort ipAllowlist) {
        this.ipAllowlist = ipAllowlist;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setClientIpResolver(ClientIpResolver clientIpResolver) {
        this.clientIpResolver = clientIpResolver;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReceipts(ReceiptIssuer receipts) {
        this.receipts = receipts;
    }

    private com.aether.gateway.core.domain.receipt.ReceiptSavingsLedger receiptSavings = new com.aether.gateway.core.domain.receipt.ReceiptSavingsLedger();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReceiptSavingsLedger(com.aether.gateway.core.domain.receipt.ReceiptSavingsLedger ledger) {
        this.receiptSavings = ledger;
    }

    /**
     * F5: quota enforcement only applies to requests that present a
     * recognized API key. Mandatory authentication on every request is
     * F9 (security hardening), not in this phase's scope; a request with
     * no {@code Authorization} header is treated as unmetered rather
     * than rejected, and cached under a shared "anonymous" namespace
     * (F4.4's isolation guarantee is about never crossing *distinct*
     * tenants, which an unauthenticated caller isn't one of).
     */
    @PostMapping(value = "/v1/chat/completions")
    public Mono<ResponseEntity<Object>> complete(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Aether-No-Cache", required = false) String noCacheHeader,
            @RequestHeader(value = "X-Aether-Cache-Threshold", required = false) String thresholdHeader,
            @RequestHeader(value = "X-Aether-Prompt", required = false) String promptReferenceHeader,
            @RequestHeader(value = "X-Aether-Session-Id", required = false) String sessionIdHeader,
            @RequestHeader(value = TIER_HEADER, required = false) String tierHeader,
            @RequestBody ChatCompletionRequestDto requestDto,
            ServerHttpRequest httpRequest) {
        return RequestInFlight.watch(quotaHolds, request -> answer(request, authorization, noCacheHeader, thresholdHeader,
                promptReferenceHeader, sessionIdHeader, tierHeader, requestDto, httpRequest));
    }

    private Mono<ResponseEntity<Object>> answer(
            RequestInFlight inFlight, String authorization, String noCacheHeader, String thresholdHeader, String promptReferenceHeader,
            String sessionIdHeader, String tierHeader, ChatCompletionRequestDto requestDto, ServerHttpRequest httpRequest) {
        String clientIp = clientIp(httpRequest);
        boolean noCachePresent = noCacheHeader != null;
        long requestStartNanos = System.nanoTime();
        // F7.2/F7.4: captured here (not threaded through every downstream
        // method signature) and read once at the very end to attach
        // X-Aether-Prompt-Version - the header is the exit criterion's
        // observable proof that a rollback took effect on the very next
        // request, no gateway restart. A fresh AtomicReference per call,
        // so no cross-request state leaks between concurrent requests.
        java.util.concurrent.atomic.AtomicReference<PromptVersion> resolvedPromptVersion = new java.util.concurrent.atomic.AtomicReference<>();
        AtomicReference<RouteSelection> resolvedSelection = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicLong trimmedBytes = new java.util.concurrent.atomic.AtomicLong();
        AtomicReference<String> flaggedToolRules = new AtomicReference<>();
        AtomicReference<String> strippedToolRules = new AtomicReference<>();
        AtomicReference<String> policyDryRunRule = new AtomicReference<>();
        AtomicReference<String> policyForcedRules = new AtomicReference<>();
        // Issue #113: the optimisation steps applied to this request, kept for the response header (and request receipts).
        AtomicReference<OptimisedRequest> optimisations = new AtomicReference<>();
        AtomicReference<String> requestedModel = new AtomicReference<>();
        AtomicReference<String> receiptKeyId = new AtomicReference<>(ANONYMOUS_NAMESPACE);
        AtomicReference<SessionGate.Check> sessionCheck = new AtomicReference<>();
        AtomicReference<CacheVerification> cacheVerification = new AtomicReference<>();
        AtomicReference<List<String>> ignoredFields = new AtomicReference<>(List.of());
        OptimizationsApplied optimizations = new OptimizationsApplied();
        return Mono.fromCallable(() -> resolveMessages(
                        promptArmReference(promptReferenceHeader, requestDto, authorization, sessionIdHeader, clientIp),
                        requestDto, resolvedPromptVersion))
                .subscribeOn(virtualThreadScheduler)
                .flatMap(effectiveDto -> {
                    RequestAttribution attribution = attributionOf(httpRequest);
                    Optional<SessionId> sessionId = parseSessionId(sessionIdHeader);
                    RunLimits runLimits = parseRunLimits(httpRequest, sessionId);
                    Optional<ApiKeyContext> resolvedKey = resolveKey(authorization);
                    boolean strict = RequestFields.strict(httpRequest.getHeaders().getFirst(RequestFields.STRICT_HEADER));
                    ChatCompletionRequest requested = withStrictParameters(mapper.toDomain(effectiveDto), strict)
                            .withAttribution(attribution.forApiKey(resolvedKey.map(ApiKeyContext::keyId).orElse(null)));
                    if (resolvedKey.isPresent() && !ipAllowlist.find(resolvedKey.get().keyId()).permits(clientIp)) {
                        return Mono.just(ipNotAllowedResponse(resolvedKey.get(), clientIp, requested, requestStartNanos));
                    }
                    if (resolvedKey.isPresent() && spendAnomalyMonitor != null && spendAnomalyMonitor.isPaused(resolvedKey.get().keyId())) {
                        return Mono.just(keyRefusedResponse(resolvedKey.get(), requested, requestStartNanos, HttpStatus.TOO_MANY_REQUESTS,
                                "key_paused_anomaly", "This API key is paused after a spend anomaly; an operator must unpause it."));
                    }
                    requestedModel.set(requested.model());
                    resolvedKey.ifPresent(key -> receiptKeyId.set(key.keyId()));
                    Optional<RouteSelection> tiering = abRoutingFor(requested, sessionId, resolvedKey, clientIp)
                            .or(() -> tierRoutingFor(requested, tierHeader, resolvedKey.orElse(null)));
                    tiering.ifPresent(resolvedSelection::set);
                    ChatCompletionRequest routedRequest = tiering
                            .map(t -> requested.withModel(t.targetAlias()))
                            .orElse(requested);
                    PolicyDecision policy = evaluatePolicies(resolvedKey, requested, routedRequest);
                    if (policy instanceof PolicyDecision.Denied denied) {
                        return Mono.just(policyDeniedResponse(denied));
                    }
                    if (policy instanceof PolicyDecision.WouldDeny wouldDeny) {
                        policyDryRunRule.set(wouldDeny.ruleId());
                    }
                    ChatCompletionRequest mappedRequest = policy instanceof PolicyDecision.Allowed allowed
                            ? routedRequest.withForced(allowed.forced())
                            : routedRequest;
                    if (policy instanceof PolicyDecision.Allowed allowed && !allowed.forcedBy().isEmpty()) {
                        policyForcedRules.set(String.join(",", allowed.forcedBy()));
                    }
                    // An unauthenticated caller is refused below, and not told what the route's providers are.
                    if (resolvedKey.isPresent() || allowAnonymous) {
                        Optional<ResponseEntity<Object>> refusal = refusalOf(effectiveDto, routedRequest.model(), strict);
                        if (refusal.isPresent()) {
                            return Mono.just(refusal.get());
                        }
                        ignoredFields.set(ignoredFieldsOf(effectiveDto));
                    }
                    PayloadOutcome payload = payloadLimitsPort.limitsFor(resolvedKey.map(ApiKeyContext::keyId).orElse(null)).apply(mappedRequest);
                    if (payload instanceof PayloadOutcome.Exceeded exceeded) {
                        return Mono.just(promptErrorResponse(HttpStatus.CONTENT_TOO_LARGE, exceeded.errorCode(), exceeded.message()));
                    }
                    PayloadOutcome.Within within = (PayloadOutcome.Within) payload;
                    trimmedBytes.set(within.trimmedBytes());
                    if (within.trimmedBytes() > 0) {
                        metricsPort.recordPayloadTrimmed(within.trimmedBytes());
                        optimizations.record("payload_trim");
                    }
                    ChatCompletionRequest domainRequest = withCacheTemplate(within.request(), resolvedPromptVersion.get(), effectiveDto.variables());
                    attachmentLimit.check(domainRequest);
                    // Validated before any quota is reserved, so a rejected
                    // header never leaves a reservation behind.
                    RouteCacheConfig routeCache = routeCacheFor(domainRequest);
                    CacheMatching cacheMatching = CacheMatching.forRoute(
                            routeCache, CacheThresholdGate.effectiveThreshold(routeCache, defaultCacheThreshold, thresholdHeader));
                    return Mono.fromCallable(() -> checkQuota(inFlight, resolvedKey, clientIp, domainRequest, sessionId, runLimits, requestStartNanos))
                            .subscribeOn(virtualThreadScheduler)
                            .flatMap(quotaOutcome -> {
                                trackedSession(quotaOutcome).ifPresent(sessionCheck::set);
                                ToolResultScreening toolScreening = screenToolResults(quotaOutcome, domainRequest);
                                List<String> toolResultFlags = List.copyOf(new java.util.TreeSet<>(toolScreening.detections().keySet()));
                                if (toolScreening instanceof ToolResultScreening.Blocked blocked) {
                                    return endingWith(inFlight, () -> Mono.just(toolResultRejectedResponse(
                                            quotaOutcome, blocked, domainRequest.withToolResultFlags(toolResultFlags), requestStartNanos)));
                                }
                                if (toolScreening instanceof ToolResultScreening.Flagged flagged) {
                                    flaggedToolRules.set(String.join(",", new java.util.TreeSet<>(flagged.detections().keySet())));
                                }
                                if (toolScreening instanceof ToolResultScreening.Stripped stripped) {
                                    strippedToolRules.set(String.join(",", new java.util.TreeSet<>(stripped.detections().keySet())));
                                }
                                ChatCompletionRequest screenedRequest = (toolScreening instanceof ToolResultScreening.Stripped stripped
                                        ? stripped.request()
                                        : domainRequest).withToolResultFlags(toolResultFlags);
                                return Mono
                                    .fromCallable(() -> screenForPii(quotaOutcome, screenedRequest))
                                    .subscribeOn(virtualThreadScheduler)
                                    .flatMap(screening -> switch (screening) {
                                        case PiiScreening.Blocked<ChatCompletionRequest> blocked ->
                                                endingWith(inFlight, () -> Mono.just(
                                                        piiBlockedResponse(quotaOutcome, blocked, domainRequest, requestStartNanos)));
                                        case PiiScreening.Passed<ChatCompletionRequest> passed -> {
                                            ChatCompletionRequest optimised = optimise(keepTemplateUnlessRedacted(passed, domainRequest), optimisations, optimizations);
                                            yield Mono
                                                .fromCallable(() -> recordPiiRedaction(passed.vault(), optimizations))
                                                .map(ignored -> {
                                                    CacheLookup lookup = checkCache(quotaOutcome, optimised, noCachePresent, routeCache, cacheMatching)
                                                            .withTier(tiering);
                                                    lookup.verification().ifPresent(cacheVerification::set);
                                                    return lookup;
                                                })
                                                .subscribeOn(virtualThreadScheduler)
                                                .flatMap(cacheLookup -> endingWith(inFlight,
                                                        () -> dispatch(inFlight, quotaOutcome, optimised, cacheLookup, requestStartNanos, passed.vault())))
                                                .doOnNext(response -> mirrorToShadow(optimised, resolvedKey, response, passed.vault(), requestStartNanos));
                                        }
                                    });
                            });
                })
                .map(response -> attachPromptVersionHeader(response, resolvedPromptVersion.get()))
                .map(response -> attachTierHeaders(response, resolvedSelection.get()))
                .map(response -> attachAbArmHeader(response, resolvedSelection.get()))
                .map(response -> attachTrimmedBytesHeader(response, trimmedBytes.get()))
                .map(response -> attachToolResultFlaggedHeader(response, flaggedToolRules.get()))
                .map(response -> attachHeader(response, TOOL_RESULT_STRIPPED_HEADER, strippedToolRules.get()))
                .map(response -> attachHeader(response, POLICY_DRY_RUN_HEADER, policyDryRunRule.get()))
                .map(response -> attachHeader(response, POLICY_FORCED_HEADER, policyForcedRules.get()))
                .map(response -> attachHeader(response, OPTIMISATIONS_HEADER,
                        Optional.ofNullable(optimisations.get()).flatMap(OptimisedRequest::headerValue).orElse(null)))
                .map(response -> attachIgnoredFields(response, ignoredFields.get()))
                .map(response -> attachRunHeaders(response, sessionCheck.get()))
                .map(response -> attachCacheVerificationHeaders(response, cacheVerification.get()))
                .map(response -> attachReceipt(response, requestedModel.get(), resolvedSelection.get(), receiptKeyId.get(), optimizations, trimmedBytes.get()))
                .onErrorResume(AttachmentsTooLargeException.class,
                        e -> Mono.just(promptErrorResponse(HttpStatus.CONTENT_TOO_LARGE, AttachmentsTooLargeException.ERROR_CODE, e.getMessage())))
                .onErrorResume(InvalidAttributionException.class,
                        e -> Mono.just(promptErrorResponse(HttpStatus.BAD_REQUEST, InvalidAttributionException.ERROR_CODE, e.getMessage())))
                .onErrorResume(InvalidRunLimitsException.class,
                        e -> Mono.just(promptErrorResponse(HttpStatus.BAD_REQUEST, "invalid_run_limits", e.getMessage())))
                .onErrorResume(InvalidSessionIdException.class,
                        e -> Mono.just(promptErrorResponse(HttpStatus.BAD_REQUEST, "invalid_session_id", e.getMessage())))
                .onErrorResume(PromptNotFoundException.class,
                        e -> Mono.just(promptErrorResponse(HttpStatus.NOT_FOUND, "prompt_not_found", e.getMessage())))
                .onErrorResume(ToolsNotSupportedException.class,
                        e -> Mono.just(promptErrorResponse(HttpStatus.BAD_REQUEST, ToolsNotSupportedException.ERROR_CODE, e.getMessage())))
                .onErrorResume(PromptVariableValidationException.class,
                        e -> Mono.just(promptErrorResponse(HttpStatus.BAD_REQUEST, "prompt_variable_validation_failed", e.getMessage())))
                // F9.4 and pre-existing ChatCompletionRequest validation
                // (blank model, empty messages): previously fell through
                // unmapped to a generic 500 - this is where the domain's
                // IllegalArgumentException actually needed to surface as
                // a client error all along.
                .onErrorResume(IllegalArgumentException.class,
                        e -> Mono.just(promptErrorResponse(HttpStatus.BAD_REQUEST, "invalid_request", e.getMessage())));
    }

    /** A body that is not this API's JSON: says which field, where the reader got that far. */
    @org.springframework.web.bind.annotation.ExceptionHandler(org.springframework.web.server.ServerWebInputException.class)
    public ResponseEntity<Object> unreadableRequest(org.springframework.web.server.ServerWebInputException e) {
        return promptErrorResponse(HttpStatus.BAD_REQUEST, "invalid_request", RequestValues.whyUnreadable(e));
    }

    private static ChatCompletionRequest withStrictParameters(ChatCompletionRequest request, boolean strict) {
        return strict ? request.withOptions(request.options().withStrict(true)) : request;
    }

    /** Fields the gateway cannot carry and may not leave out: decided before any quota is reserved. */
    private Optional<ResponseEntity<Object>> refusalOf(ChatCompletionRequestDto dto, String routeAlias, boolean strict) {
        List<String> refused = RequestFields.refused(dto);
        if (!refused.isEmpty()) {
            List<String> providers = routingSource.routeFor(routeAlias).stream()
                    .flatMap(route -> route.chain().stream()).map(ChainMember::provider).distinct().toList();
            return Optional.of(promptErrorResponse(HttpStatus.BAD_REQUEST, RequestFields.UNSUPPORTED,
                    RequestFields.refusal(refused, dto.model(), providers)));
        }
        List<String> ignored = RequestFields.ignored(dto);
        return strict && !ignored.isEmpty()
                ? Optional.of(promptErrorResponse(HttpStatus.BAD_REQUEST, RequestFields.UNSUPPORTED, RequestFields.strictRefusal(ignored)))
                : Optional.empty();
    }

    private static List<String> ignoredFieldsOf(ChatCompletionRequestDto dto) {
        List<String> ignored = RequestFields.ignored(dto);
        if (!ignored.isEmpty() && log.isDebugEnabled()) {
            log.debug("Request fields sent to no provider for model {}: {}", dto.model(), RequestFields.header(List.of(), ignored));
        }
        return ignored;
    }

    /** Adds the fields the gateway left out to the parameters the provider ignored, if any. */
    private static ResponseEntity<Object> attachIgnoredFields(ResponseEntity<Object> response, List<String> fields) {
        if (fields.isEmpty() || !response.getStatusCode().is2xxSuccessful()) {
            return response;
        }
        String byTheProvider = response.getHeaders().getFirst(RequestFields.IGNORED_HEADER);
        List<String> parameters = byTheProvider == null ? List.of() : List.of(byTheProvider.split(","));
        return ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .headers(headers -> headers.set(RequestFields.IGNORED_HEADER, RequestFields.header(parameters, fields)))
                .body(response.getBody());
    }

    private static void ignoredParametersHeader(ResponseEntity.BodyBuilder builder, java.util.Set<RequestParameter> ignored) {
        if (!ignored.isEmpty()) {
            builder.header(RequestFields.IGNORED_HEADER, RequestFields.header(RequestParameter.wireNames(ignored), List.of()));
        }
    }

    /** What a cached answer was generated without, of the parameters this request sets. */
    private java.util.Set<RequestParameter> ignoredByTheCachedAnswer(String responseBodyJson, ChatCompletionRequest request) {
        java.util.Set<RequestParameter> asked = RequestParameter.askedForBy(request);
        return mapper.ignoredParametersFromJson(responseBodyJson).stream()
                .filter(asked::contains).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static final class InvalidSessionIdException extends RuntimeException {
        InvalidSessionIdException(String message) {
            super(message);
        }
    }

    private static final class InvalidRunLimitsException extends RuntimeException {
        InvalidRunLimitsException(String message) {
            super(message);
        }
    }

    /** Issue #110: per-run budget and step ceiling, only meaningful together with a session. */
    private static RunLimits parseRunLimits(ServerHttpRequest httpRequest, Optional<SessionId> sessionId) {
        RunLimits limits;
        try {
            limits = RunLimits.fromHeaders(
                    httpRequest.getHeaders().getFirst(RUN_BUDGET_HEADER), httpRequest.getHeaders().getFirst(RUN_MAX_STEPS_HEADER));
        } catch (IllegalArgumentException e) {
            throw new InvalidRunLimitsException(e.getMessage());
        }
        if (!limits.isEmpty() && sessionId.isEmpty()) {
            throw new InvalidRunLimitsException("Run limits require X-Aether-Session-Id");
        }
        return limits;
    }

    private static Optional<SessionGate.Check.Tracked> trackedSession(QuotaOutcome outcome) {
        SessionGate.Check check = switch (outcome) {
            case QuotaOutcome.Proceed proceed -> proceed.session();
            default -> null;
        };
        return check instanceof SessionGate.Check.Tracked tracked ? Optional.of(tracked) : Optional.empty();
    }

    private static ResponseEntity<Object> attachRunHeaders(ResponseEntity<Object> response, SessionGate.Check check) {
        if (!(check instanceof SessionGate.Check.Tracked tracked) || tracked.run().isEmpty()) {
            return response;
        }
        String sessionCost = response.getHeaders().getFirst(SESSION_COST_HEADER);
        SessionTotals totals = sessionCost == null
                ? tracked.totals()
                : new SessionTotals(tracked.totals().turns(), tracked.totals().tokens(), new java.math.BigDecimal(sessionCost));
        ResponseEntity<Object> withBudget = attachHeader(response, RUN_BUDGET_REMAINING_HEADER,
                tracked.run().remainingBudgetUsd(totals).map(java.math.BigDecimal::toPlainString).orElse(null));
        return attachHeader(withBudget, RUN_STEPS_REMAINING_HEADER,
                tracked.run().remainingSteps(totals).map(String::valueOf).orElse(null));
    }

    private static RequestAttribution attributionOf(ServerHttpRequest httpRequest) {
        return RequestAttribution.fromHeaders(
                httpRequest.getHeaders().getFirst(RequestAttribution.CUSTOMER_HEADER),
                httpRequest.getHeaders().getFirst(RequestAttribution.FEATURE_HEADER));
    }

    private static Optional<SessionId> parseSessionId(String header) {
        try {
            return SessionId.fromHeader(header);
        } catch (IllegalArgumentException e) {
            throw new InvalidSessionIdException(e.getMessage());
        }
    }

    /**
     * Issues #28 and #29: the tiered or A/B route the client asked for, the chain route chosen to serve it,
     * and the tier decision or A/B arm that chose it (exactly one of the two is set).
     */
    private record RouteSelection(String routeAlias, String targetAlias, TierDecision decision, String abArm) {
        Optional<TierDecision> tierDecision() {
            return Optional.ofNullable(decision);
        }
    }

    /** Issue #28: a tiered route picks its cheap or strong tier here; any other route is left alone and ignores X-Aether-Tier. */
    private Optional<RouteSelection> tierRoutingFor(ChatCompletionRequest request, String tierHeader, ApiKeyContext key) {
        return routingSource.routeFor(request.model())
                .flatMap(RouteConfig::tiering)
                .map(policy -> {
                    TierDecision decision = TierSelector.decide(policy, request, Tier.fromHeader(tierHeader),
                            question -> askTierClassifier(question.withAttribution(request.attribution()), key));
                    metricsPort.recordTierDecision(request.model(), decision);
                    return new RouteSelection(request.model(), decision.targetAlias(), decision, null);
                });
    }

    /**
     * Issue #28: the model classifier's question goes through the gateway's own routing, so its route may use any
     * provider. The call is the caller's: it is reserved against and reconciled to their key's quota (a rejection
     * skips the call, so the strong tier serves) and logged under their key and attribution, on the classifier's route.
     */
    private String askTierClassifier(ChatCompletionRequest question, ApiKeyContext key) {
        return askOnBehalfOf(question, key, "tier classifier", null, cost -> { });
    }

    /** Issues #28 and #111: a gateway-initiated model question, charged to the caller, answered with the model's text. */
    private String askOnBehalfOf(
            ChatCompletionRequest question, ApiKeyContext key, String classifier, UUID linkedRequestId, java.util.function.Consumer<BigDecimal> costSink) {
        return chargedClassifierCall(question, key, classifier, linkedRequestId, costSink).response().choices().stream()
                .findFirst()
                .map(choice -> choice.message().content())
                .orElseThrow(() -> new IllegalStateException(classifier + " route returned no choices"));
    }

    /**
     * Issues #28 and #31: a classifier's own model call is the caller's. It is reserved against and reconciled to
     * their key's quota and admitted against their customer budget (a refusal skips the call and throws, so the
     * classifier's fallback applies), then logged under their key and attribution on the classifier's route, charged
     * to the customer budget and counted in the key's spend-anomaly window.
     */
    private ProviderResponse.Completion chargedClassifierCall(ChatCompletionRequest question, ApiKeyContext key, String classifier) {
        return chargedClassifierCall(question, key, classifier, null, cost -> { });
    }

    private ProviderResponse.Completion chargedClassifierCall(
            ChatCompletionRequest question, ApiKeyContext key, String classifier, UUID linkedRequestId, java.util.function.Consumer<BigDecimal> costSink) {
        QuotaHolds.Hold hold = quotaHolds.open();
        if (key != null) {
            long estimatedTokens = tokenEstimator.estimatePessimisticTotal(question);
            QuotaHolds.Outcome reserved = hold.reserve(key, UUID.randomUUID().toString(), estimatedTokens, customerCharge(question, estimatedTokens));
            if (reserved instanceof QuotaHolds.Outcome.Rejected) {
                throw new IllegalStateException("the key's quota rejected the " + classifier + " call");
            }
            if (reserved instanceof QuotaHolds.Outcome.OverCustomerBudget) {
                throw new IllegalStateException("the customer's budget rejected the " + classifier + " call");
            }
        }
        long start = System.nanoTime();
        ProviderResponse answer;
        try {
            answer = chatCompletionUseCase.complete(question);
            hold.settle(usageOf(answer).totalTokens());
        } finally {
            hold.release();
        }
        if (answer instanceof ProviderResponse.ProviderError error && error.usage().isPresent()) {
            logClassifierCall(question, key, usageOf(error), chargedBy(error.usage(), error.endedBy()), error.upstreamAttempts(),
                    error.failoverChain(), "FAILED", error.errorCode(), elapsedMillis(start), linkedRequestId);
        }
        if (!(answer instanceof ProviderResponse.Completion completion)) {
            throw new IllegalStateException(classifier + " route did not complete");
        }
        costSink.accept(logClassifierCall(question, key, completion.response().usage(), ServingModel.of(completion), completion.upstreamAttempts(),
                completion.failoverChain(), "OK", null, elapsedMillis(start), linkedRequestId));
        return completion;
    }

    private BigDecimal logClassifierCall(
            ChatCompletionRequest question, ApiKeyContext key, Usage usage, ServingModel servedBy, int attempts, List<String> failoverChain,
            String status, String errorCode, long totalMs, UUID linkedRequestId) {
        String servedByProvider = servedBy.provider();
        ServingModel serving = servingOn(question.model(), servedBy);
        String model = Optional.ofNullable(serving.model()).orElse(question.model());
        ModelPricing pricing = pricingOf(serving, question.model());
        BigDecimal costUsd = pricing != null ? CostCalculator.costUsd(pricing, usage) : BigDecimal.ZERO;
        String provider = servedByProvider != null ? servedByProvider : (pricing != null ? pricing.provider() : null);
        String keyTag = key != null ? key.keyId() : ANONYMOUS_NAMESPACE;
        requestLogPort.log(new RequestLogEntry(
                UUID.randomUUID(), key != null ? UUID.fromString(key.keyId()) : ANONYMOUS_API_KEY_ID, null, question.model(), provider, model,
                null, null, false, "BYPASS", null, usage.promptTokens(), usage.completionTokens(), costUsd, BigDecimal.ZERO,
                (int) totalMs, (int) totalMs, attempts, failoverChain, status, errorCode, Instant.now(),
                null, List.of(), null, null, null)
                .withAttribution(question.attribution().customerId(), question.attribution().featureId())
                .withLinkedRequest(linkedRequestId));
        customerBudgets.charge(key != null ? key.keyId() : null, question.attribution(), costUsd);
        if (key != null && spendAnomalyMonitor != null) {
            spendAnomalyMonitor.record(key.keyId(), costUsd);
        }
        metricsPort.recordRequest(new RequestMetrics(
                provider, model, question.model(), keyTag, "BYPASS", status, totalMs, usage.promptTokens(), usage.completionTokens(),
                costUsd.doubleValue(), 0.0, usage.cacheWriteTokens(), usage.cacheReadTokens(), 0.0));
        return costUsd;
    }

    /**
     * Issue #29: when the served route has a shadow block, a sampled share of its requests is sent to the candidate
     * route as well, on another thread, after the client's response is built. The request mirrored is the one
     * dispatched, so PII redaction and optimisation already apply; the primary's answer is kept only when no PII was
     * redacted from it, so shadow records never hold restored PII.
     */
    private void mirrorToShadow(ChatCompletionRequest dispatched, Optional<ApiKeyContext> key, ResponseEntity<Object> response,
                                PiiVault vault, long requestStartNanos) {
        if (shadowMirror == null || !response.getStatusCode().is2xxSuccessful()) {
            return;
        }
        routingSource.routeFor(dispatched.model()).flatMap(RouteConfig::shadow).ifPresent(policy -> {
            String primaryOutput = vault.isEmpty() && response.getBody() instanceof ChatCompletionResponseDto dto
                    ? dto.choices().stream().findFirst().map(choice -> choice.message().content()).orElse(null)
                    : null;
            shadowMirror.mirror(policy, new ShadowMirror.Primary(dispatched.model(), UUID.randomUUID().toString(), dispatched,
                    key.map(ApiKeyContext::keyId).orElse(null), (int) elapsedMillis(requestStartNanos), primaryOutput));
        });
    }

    /**
     * Issue #29: a shadow or judge call goes through the gateway's own routing, so the candidate may be any provider.
     * It is priced like any other call and counted in the request metrics under the "shadow" key tag, but it is not
     * reserved against the caller's key quota, charged to their customer budget, or written to the request log:
     * its spend is kept in the shadow record and limited by the route's own daily shadow budget.
     */
    private ShadowMirror.Call callShadowRoute(ChatCompletionRequest request) {
        long start = System.nanoTime();
        ProviderResponse.Completion completion = switch (chatCompletionUseCase.complete(request)) {
            case ProviderResponse.Completion done -> done;
            default -> throw new IllegalStateException("shadow route did not complete");
        };
        long totalMs = elapsedMillis(start);
        Usage usage = completion.response().usage();
        ServingModel serving = servingOn(request.model(), ServingModel.of(completion));
        String model = Optional.ofNullable(serving.model()).orElse(request.model());
        ModelPricing pricing = pricingOf(serving, request.model());
        BigDecimal costUsd = pricing != null ? CostCalculator.costUsd(pricing, usage) : BigDecimal.ZERO;
        String provider = completion.servedByProvider() != null ? completion.servedByProvider() : (pricing != null ? pricing.provider() : null);
        metricsPort.recordRequest(new RequestMetrics(
                provider, model, request.model(), SHADOW_KEY_TAG, "BYPASS", "OK", totalMs, usage.promptTokens(), usage.completionTokens(),
                costUsd.doubleValue(), 0.0, usage.cacheWriteTokens(), usage.cacheReadTokens(), 0.0));
        String output = completion.response().choices().stream().findFirst().map(choice -> choice.message().content()).orElse(null);
        return new ShadowMirror.Call("OK", null, (int) totalMs, usage.promptTokens(), usage.completionTokens(), costUsd, output);
    }

    /**
     * Issue #29: on an A/B route whose arms name prompt versions, the caller's {@code X-Aether-Prompt} is rewritten to
     * the assigned arm's version. Assignment is a pure hash, so this agrees with the arm chosen for routing later.
     */
    private String promptArmReference(String promptReferenceHeader, ChatCompletionRequestDto requestDto, String authorization,
                                      String sessionIdHeader, String clientIp) {
        if (promptReferenceHeader == null || requestDto.model() == null) {
            return promptReferenceHeader;
        }
        return routingSource.routeFor(requestDto.model())
                .flatMap(RouteConfig::abSplit)
                .filter(policy -> policy.arms().stream().anyMatch(arm -> arm.prompt().isPresent()))
                .map(policy -> AbAssigner.assign(policy, requestDto.model(),
                        stickyValue(policy, parseSessionId(sessionIdHeader), resolveKey(authorization), clientIp)))
                .map(arm -> arm.promptReference(promptReferenceHeader))
                .orElse(promptReferenceHeader);
    }

    private static String stickyValue(
            com.aether.gateway.core.domain.experiment.AbPolicy policy, Optional<SessionId> sessionId, Optional<ApiKeyContext> key, String clientIp) {
        String keyIdentity = key.map(ApiKeyContext::keyId).orElse("anonymous:" + clientIp);
        return policy.stickiness().stickyValue(sessionId.map(SessionId::value), keyIdentity);
    }

    /** Issue #29: an A/B route assigns the caller a sticky arm, keyed on the API key (or client IP when anonymous) or the session. */
    private Optional<RouteSelection> abRoutingFor(
            ChatCompletionRequest request, Optional<SessionId> sessionId, Optional<ApiKeyContext> key, String clientIp) {
        return routingSource.routeFor(request.model())
                .flatMap(RouteConfig::abSplit)
                .map(policy -> {
                    AbArm arm = AbAssigner.assign(policy, request.model(), stickyValue(policy, sessionId, key, clientIp));
                    metricsPort.recordAbAssignment(request.model(), arm.name());
                    return new RouteSelection(request.model(), arm.routeAlias(), null, arm.name());
                });
    }

    private static ResponseEntity<Object> attachAbArmHeader(ResponseEntity<Object> response, RouteSelection selection) {
        if (selection == null || selection.abArm() == null) {
            return response;
        }
        return ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .header(AB_ARM_HEADER, selection.abArm())
                .body(response.getBody());
    }

    private static ResponseEntity<Object> attachTierHeaders(ResponseEntity<Object> response, RouteSelection selection) {
        if (selection == null || selection.decision() == null) {
            return response;
        }
        TierDecision decision = selection.decision();
        return ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .header(TIER_HEADER, decision.effective().label())
                .header(TIER_CLASSIFIED_HEADER, decision.classified().label())
                .body(response.getBody());
    }

    private static PiiVault recordPiiRedaction(PiiVault vault, OptimizationsApplied optimizations) {
        if (!vault.isEmpty()) {
            optimizations.record("pii_redaction");
        }
        return vault;
    }

    /**
     * Issue #108: a signed receipt for a successful completion, built from what the response already
     * says (cost header or the stream's final {@code aether} chunk, cache header, usage) plus the
     * request's route selection, so it adds no provider call. A non-streamed response carries it in
     * {@code X-Aether-Receipt} (and in the body's {@code aether.receipt} when configured); a stream,
     * whose headers are sent before its cost is known, carries it on the final {@code aether} chunk.
     * The counterfactual prices the same usage on the route the client asked for (the strong tier of a
     * tiered route) at its primary chain member, plus any tokens payload trimming removed.
     */
    private ResponseEntity<Object> attachReceipt(
            ResponseEntity<Object> response, String requestedModel, RouteSelection selection, String keyId,
            OptimizationsApplied optimizations, long trimmedBytes) {
        if (!receipts.issuesFor(keyId) || !response.getStatusCode().is2xxSuccessful()) {
            return response;
        }
        ReceiptRequest request = new ReceiptRequest(requestedModel, selection, keyId, optimizations, trimmedBytes / BYTES_PER_TOKEN, response.getHeaders());
        if (response.getBody() instanceof ChatCompletionResponseDto dto) {
            String costHeader = response.getHeaders().getFirst(COST_HEADER);
            String signed = signReceipt(request, costHeader != null ? new BigDecimal(costHeader) : BigDecimal.ZERO,
                    dto.usage() != null ? dto.usage().toDomain() : Usage.of(0, 0), dto.model(),
                    Optional.ofNullable(response.getHeaders().getFirst(TIER_SAVINGS_HEADER)).map(BigDecimal::new));
            String encoded = java.util.Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(signed.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            ResponseEntity<Object> withHeader = attachHeader(response, RECEIPT_HEADER, encoded);
            return receipts.inBody()
                    ? ResponseEntity.status(withHeader.getStatusCode()).headers(withHeader.getHeaders()).body(dto.withReceipt(signed))
                    : withHeader;
        }
        if (response.getBody() instanceof Flux<?> events) {
            return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders())
                    .body(events.map(event -> withStreamReceipt(event, request)));
        }
        return response;
    }

    private static final long BYTES_PER_TOKEN = 4;

    private record ReceiptRequest(
            String requestedModel, RouteSelection selection, String keyId, OptimizationsApplied optimizations,
            long trimmedTokens, org.springframework.http.HttpHeaders headers) {
    }

    private Object withStreamReceipt(Object event, ReceiptRequest request) {
        if (!(event instanceof ServerSentEvent<?> sse) || !(sse.data() instanceof String data) || !data.contains("\"aether\"")) {
            return event;
        }
        StreamChunkResponseDto chunk = mapper.streamChunkFromJson(data);
        if (chunk.aether() == null || !chunk.choices().isEmpty()) {
            return event;
        }
        String signed = signReceipt(request, chunk.aether().costUsd(),
                chunk.usage() != null ? chunk.usage().toDomain() : Usage.of(0, 0), chunk.model(), Optional.empty());
        return ServerSentEvent.builder(mapper.toJson(new StreamChunkResponseDto(chunk.id(), chunk.object(), chunk.created(), chunk.model(),
                chunk.choices(), chunk.usage(), chunk.aether().withReceipt(signed)))).build();
    }

    private String signReceipt(ReceiptRequest request, BigDecimal servedCost, Usage usage, String servedModel, Optional<BigDecimal> tierSavings) {
        BigDecimal judgeCost = Optional.ofNullable(request.headers().getFirst(CACHE_VERIFY_COST_HEADER)).map(BigDecimal::new).orElse(BigDecimal.ZERO);
        BigDecimal cost = servedCost.add(judgeCost);
        String cacheHeader = request.headers().getFirst(CACHE_HEADER);
        String cache = "EXACT_HIT".equals(cacheHeader) ? "exact"
                : "SEMANTIC_HIT".equals(cacheHeader) || "SEMANTIC_VERIFIED_HIT".equals(cacheHeader) ? "semantic" : "miss";
        boolean cacheHit = !cache.equals("miss");
        if (cacheHit) {
            request.optimizations().record("cache");
        }
        RouteSelection selection = request.selection();
        Optional<TierDecision> tierDecision = Optional.ofNullable(selection).flatMap(RouteSelection::tierDecision);
        if (tierDecision.map(decision -> decision.effective() == Tier.CHEAP).orElse(false)) {
            request.optimizations().record("tier");
        }
        BigDecimal routing = tierSavings
                .map(servedCost::add)
                .orElseGet(() -> counterfactualCost(request.requestedModel(), selection, usage)
                        .filter(counterfactual -> counterfactual.compareTo(servedCost) > 0)
                        .orElse(servedCost));
        BigDecimal withoutGateway = routing.add(trimmingSaving(request, usage));
        String failoverChain = request.headers().getFirst(FAILOVER_CHAIN_HEADER);
        Receipt receipt = new Receipt(
                "rcpt_" + UUID.randomUUID(),
                cost,
                withoutGateway,
                (cacheHit ? (long) usage.promptTokens() + usage.completionTokens() : 0) + request.trimmedTokens(),
                withoutGateway.subtract(cost),
                request.requestedModel(),
                servedModel,
                selection != null ? selection.routeAlias() : request.requestedModel(),
                tierDecision.map(decision -> decision.effective().label()).orElse(null),
                selection != null ? selection.abArm() : null,
                cache,
                failoverChain != null && failoverChain.contains(","),
                request.optimizations().names());
        receiptSavings.record(request.keyId(), receipt);
        return receipts.keyRing().sign(receipt).toJson();
    }

    /** What the tokens payload trimming removed would have cost as input on the counterfactual route. */
    private BigDecimal trimmingSaving(ReceiptRequest request, Usage usage) {
        if (request.trimmedTokens() == 0) {
            return BigDecimal.ZERO;
        }
        int trimmed = (int) request.trimmedTokens();
        Usage untrimmed = new Usage(usage.promptTokens() + trimmed, usage.completionTokens(), usage.totalTokens() + trimmed,
                usage.cacheWriteTokens(), usage.cacheReadTokens());
        return counterfactualCost(request.requestedModel(), request.selection(), untrimmed)
                .flatMap(withTrimmed -> counterfactualCost(request.requestedModel(), request.selection(), usage).map(withTrimmed::subtract))
                .orElse(BigDecimal.ZERO);
    }

    private Optional<BigDecimal> counterfactualCost(String requestedModel, RouteSelection selection, Usage usage) {
        String baselineAlias = selection == null ? requestedModel
                : selection.abArm() != null ? selection.targetAlias()
                : routingSource.routeFor(selection.routeAlias()).flatMap(RouteConfig::tiering)
                        .map(policy -> policy.strongAlias()).orElse(selection.targetAlias());
        return pricingOfPrimary(baselineAlias).map(pricing -> CostCalculator.costUsd(pricing, usage));
    }

    private static ResponseEntity<Object> attachTrimmedBytesHeader(ResponseEntity<Object> response, long trimmedBytes) {
        if (trimmedBytes == 0) {
            return response;
        }
        return ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .header(TRIMMED_BYTES_HEADER, String.valueOf(trimmedBytes))
                .body(response.getBody());
    }

    /**
     * Issue #32: policies see the route alias the client asked for (before
     * any tier rewrite) and run before quota, so a denied request reserves
     * nothing. Per-key controls such as PII, payload limits and session
     * caps still apply to whatever the policies allow.
     */
    private PolicyDecision evaluatePolicies(Optional<ApiKeyContext> key, ChatCompletionRequest requested, ChatCompletionRequest effective) {
        var request = PolicyRequests.forRoute(key, requested.model(), routingSource.routeFor(effective.model()),
                effective.temperature(), effective.options().maxTokens(), effective.options().topP());
        return PolicyRequests.evaluateAndRecord(policies.current(), request, key, metricsPort);
    }

    private ResponseEntity<Object> ipNotAllowedResponse(
            ApiKeyContext key, String clientIp, ChatCompletionRequest domainRequest, long requestStartNanos) {
        log.info("key {} refused: client address {} is not in its IP allowlist", key.keyId(), clientIp);
        return keyRefusedResponse(key, domainRequest, requestStartNanos, HttpStatus.FORBIDDEN, "ip_not_allowed",
                "This API key may not be used from address " + clientIp);
    }

    /** Issue #116: a recognised key refused before quota (IP allowlist, anomaly pause), counted and request-logged against the key. */
    private ResponseEntity<Object> keyRefusedResponse(
            ApiKeyContext key, ChatCompletionRequest domainRequest, long requestStartNanos,
            HttpStatus status, String code, String detail) {
        metricsPort.recordKeyRefusal(code);
        long totalMs = elapsedMillis(requestStartNanos);
        recordObservability(new SessionGate.Check.NoSession(), domainRequest, key, ServingModel.NONE, "BYPASS", false, null,
                0, 0, totalMs, totalMs, 0, List.of(), code.toUpperCase(java.util.Locale.ROOT), code);
        var body = new ErrorEnvelopeDto("https://aether.dev/problems/" + code, code, status.value(), detail, "/v1/chat/completions");
        return ResponseEntity.status(status).body((Object) body);
    }

    private ResponseEntity<Object> policyDeniedResponse(PolicyDecision.Denied denied) {
        var body = new ErrorEnvelopeDto(
                "https://aether.dev/problems/policy_denied", "policy_denied", HttpStatus.FORBIDDEN.value(),
                "Denied by policy rule '" + denied.ruleId() + "': " + denied.reason(), "/v1/chat/completions");
        return ResponseEntity.status(HttpStatus.FORBIDDEN).header(POLICY_RULE_HEADER, denied.ruleId()).body((Object) body);
    }

    private static ResponseEntity<Object> attachHeader(ResponseEntity<Object> response, String name, String value) {
        if (value == null) {
            return response;
        }
        return ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .header(name, value)
                .body(response.getBody());
    }

    private static ResponseEntity<Object> attachToolResultFlaggedHeader(ResponseEntity<Object> response, String rules) {
        if (rules == null) {
            return response;
        }
        return ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .header(TOOL_RESULT_FLAGGED_HEADER, rules)
                .body(response.getBody());
    }

    private ResponseEntity<Object> attachPromptVersionHeader(ResponseEntity<Object> response, PromptVersion version) {
        if (version == null) {
            return response;
        }
        return ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .header("X-Aether-Prompt-Version", String.valueOf(version.version()))
                .body(response.getBody());
    }

    /**
     * F7.2: when {@code X-Aether-Prompt} is present, resolves and
     * renders the referenced prompt version (F7.6's strict variable
     * validation applies here) and returns a DTO with {@code messages}
     * replaced by the rendered result; the request's own {@code
     * messages} field, if any, is ignored in that case. Absent the
     * header, the DTO passes through unchanged - fully backward
     * compatible with raw-message requests.
     */
    private ChatCompletionRequestDto resolveMessages(
            String promptReferenceHeader, ChatCompletionRequestDto requestDto, java.util.concurrent.atomic.AtomicReference<PromptVersion> resolvedPromptVersion) {
        if (promptReferenceHeader == null) {
            return requestDto;
        }
        PromptReference reference = PromptReference.parse(promptReferenceHeader);
        PromptVersion version = reference.version()
                .map(v -> promptRegistryPort.findByNameAndVersion(reference.promptName(), v))
                .orElseGet(() -> promptRegistryPort.findByNameAndAlias(reference.promptName(), reference.alias().orElseThrow()))
                .orElseThrow(() -> new PromptNotFoundException(promptReferenceHeader));
        resolvedPromptVersion.set(version);

        Map<String, String> variables = requestDto.variables() != null ? requestDto.variables() : Map.of();
        List<ChatMessage> rendered = PromptTemplateRenderer.render(version.template(), version.variables(), variables);
        List<ChatMessageDto> renderedMessages = rendered.stream()
                .map(m -> new ChatMessageDto(m.role(), m.content()))
                .toList();
        return requestDto.withMessages(renderedMessages);
    }

    private ResponseEntity<Object> promptErrorResponse(HttpStatus status, String errorCode, String message) {
        var body = new ErrorEnvelopeDto(
                "https://aether.dev/problems/" + errorCode, errorCode, status.value(), message, "/v1/chat/completions");
        return ResponseEntity.status(status).body((Object) body);
    }

    private sealed interface QuotaOutcome {
        record Unmetered(SessionGate.Check session) implements QuotaOutcome {
        }

        record Proceed(ApiKeyContext key, QuotaDecision.Allowed allowed, QuotaHolds.Hold hold, long estimatedTokens, SessionGate.Check session) implements QuotaOutcome {
        }

        record Rejected(QuotaDecision.Rejected rejected, SessionGate.Check session) implements QuotaOutcome {
        }

        /** F9.5: the anonymous path only - a real API key is already covered by {@link Rejected}'s per-key quota. */
        record SessionRejected(ApiKeyContext key, SessionGate.Check.Rejected rejection) implements QuotaOutcome {
        }

        record IpRateLimited() implements QuotaOutcome {
        }

        /** Issue #109: the key had quota, but the request's end customer is over its monthly budget. */
        record CustomerBudgetExceeded(ApiKeyContext key, SessionGate.Check session) implements QuotaOutcome {
        }

        /** No usable API key, and this deployment does not serve anonymous traffic. */
        record Unauthenticated() implements QuotaOutcome {
        }

        /** The client went away while the quota was being checked; nobody is told anything. */
        record GivenUp() implements QuotaOutcome {
        }
    }

    /**
     * The cache's decision for one request. {@code entryId} is the request's own request-log id, chosen up front so a
     * cache judge's call (issue #111) can be logged linked to it before the request itself is logged.
     */
    private record CacheLookup(
            String namespace, CacheDecision decision, RouteCacheConfig routeCache, CacheMatching matching, Optional<RouteSelection> tier,
            UUID entryId, Optional<CacheVerification> verification) {
        CacheLookup(String namespace, CacheDecision decision, RouteCacheConfig routeCache, CacheMatching matching) {
            this(namespace, decision, routeCache, matching, Optional.empty(), UUID.randomUUID(), Optional.empty());
        }

        CacheLookup withTier(Optional<RouteSelection> tiering) {
            return new CacheLookup(namespace, decision, routeCache, matching, tiering, entryId, verification);
        }

        CacheLookup verified(CacheDecision verdict, CacheVerification judged) {
            return new CacheLookup(namespace, verdict, routeCache, matching, tier, entryId, Optional.of(judged));
        }
    }

    /** Issue #111: what a cache judge said about one near-match, how long it took and what its call cost. */
    private record CacheVerification(SemanticCacheJudge.Verdict verdict, long latencyMs, BigDecimal costUsd) {
    }

    /** F9.5 / issue #116: the connection's address, or the forwarded client address when it came through a trusted proxy. */
    private String clientIp(ServerHttpRequest request) {
        return clientIpResolver.resolve(request);
    }

    private Optional<ApiKeyContext> resolveKey(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            return Optional.empty();
        }
        String rawKey = authorization.startsWith("Bearer ") ? authorization.substring(7) : authorization;
        return apiKeyLookupPort.findByRawKey(rawKey);
    }

    private QuotaOutcome checkQuota(
            RequestInFlight inFlight, Optional<ApiKeyContext> resolvedKey, String clientIp, ChatCompletionRequest domainRequest,
            Optional<SessionId> sessionId, RunLimits runLimits, long requestStartNanos) {
        QuotaOutcome outcome;
        if (resolvedKey.isEmpty()) {
            outcome = anonymousOutcome(clientIp, sessionId);
        } else {
            ApiKeyContext key = resolvedKey.get();
            key.requireThinkingWithinCap(domainRequest.thinking());
            outcome = checkQuotaForKey(inFlight, key, domainRequest, sessionId, runLimits, requestStartNanos);
        }
        if (outcome instanceof QuotaOutcome.Unmetered unmetered) {
            inFlight.ifAbandoned(() -> abandonedBeforeAnyCall(inFlight, unmetered.session(), domainRequest, null, requestStartNanos));
        }
        return outcome;
    }

    /** A step that ends the request, unless its client has gone: what it answered would be neither sent nor logged as it happened. */
    private static Mono<ResponseEntity<Object>> endingWith(RequestInFlight request, Supplier<Mono<ResponseEntity<Object>>> step) {
        if (!request.claimEnd()) {
            return Mono.empty();
        }
        try {
            return step.get();
        } catch (RuntimeException | Error e) {
            request.hold().release();
            throw e;
        }
    }

    private void abandonedBeforeAnyCall(
            RequestInFlight inFlight, SessionGate.Check session, ChatCompletionRequest domainRequest, ApiKeyContext key, long requestStartNanos) {
        long totalMs = elapsedMillis(requestStartNanos);
        recordObservability(session, domainRequest, key, ServingModel.NONE, "BYPASS", false, null,
                0, 0, totalMs, totalMs, NOTHING_CALLED, List.of(), CANCELLED, inFlight.cancelledAs());
    }

    /**
     * A request with no key, or one this gateway does not recognise, is
     * unmetered: no quota bounds it, no budget is charged, and its usage
     * is attributable to nobody. Serving it means proxying to whatever
     * real provider credentials the operator configured, so it is
     * refused unless the operator has explicitly opted in.
     *
     * <p>An unrecognised key is deliberately treated exactly like no key
     * at all: leaking "that key exists but is wrong" versus "that key
     * does not exist" would turn this endpoint into a key oracle.
     */
    private QuotaOutcome anonymousOutcome(String clientIp, Optional<SessionId> sessionId) {
        if (!allowAnonymous) {
            return new QuotaOutcome.Unauthenticated();
        }
        return ipRateLimitPort.tryConsume(clientIp) ? new QuotaOutcome.Unmetered(sessionGate.check(null, sessionId, List.of())) : new QuotaOutcome.IpRateLimited();
    }

    private QuotaOutcome checkQuotaForKey(
            RequestInFlight inFlight, ApiKeyContext key, ChatCompletionRequest domainRequest, Optional<SessionId> sessionId, RunLimits runLimits,
            long requestStartNanos) {
        SessionGate.Check session = sessionGate.check(key.keyId(), sessionId, domainRequest.messages(), runLimits);
        if (session instanceof SessionGate.Check.Rejected rejection) {
            return new QuotaOutcome.SessionRejected(key, rejection);
        }
        // Before anything is reserved: the client may leave while it is.
        inFlight.ifAbandoned(() -> abandonedBeforeAnyCall(inFlight, session, domainRequest, key, requestStartNanos));
        QuotaHolds.Hold hold = inFlight.hold();
        long estimatedTokens = tokenEstimator.estimatePessimisticTotal(domainRequest);
        try {
            return switch (hold.reserve(key, UUID.randomUUID().toString(), estimatedTokens, customerCharge(domainRequest, estimatedTokens))) {
                case QuotaHolds.Outcome.Admitted admitted -> new QuotaOutcome.Proceed(key, admitted.allowed(), hold, estimatedTokens, session);
                case QuotaHolds.Outcome.OverCustomerBudget over -> {
                    sessionGate.release(session);
                    yield new QuotaOutcome.CustomerBudgetExceeded(key, session);
                }
                case QuotaHolds.Outcome.Rejected refused -> {
                    sessionGate.release(session);
                    yield new QuotaOutcome.Rejected(refused.rejected(), session);
                }
            };
        } catch (CancellationException clientGone) {
            boolean interrupted = Thread.interrupted();
            sessionGate.release(session);
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            return new QuotaOutcome.GivenUp();
        }
    }

    private QuotaHolds.CustomerCharge customerCharge(ChatCompletionRequest request, long estimatedTokens) {
        return new QuotaHolds.CustomerCharge(customerBudgets, request.attribution(), estimatedCostUsd(request, estimatedTokens));
    }

    /** F4: skipped entirely (and the underlying quota reservation left untouched) when the quota check already rejected the request. */
    private CacheLookup checkCache(
            QuotaOutcome quotaOutcome, ChatCompletionRequest domainRequest, boolean noCachePresent,
            RouteCacheConfig routeCache, CacheMatching matching) {
        if (quotaOutcome instanceof QuotaOutcome.Rejected) {
            return new CacheLookup(ANONYMOUS_NAMESPACE, new CacheDecision.Bypass("quota_rejected"), RouteCacheConfig.DISABLED, matching);
        }
        if (quotaOutcome instanceof QuotaOutcome.SessionRejected) {
            return new CacheLookup(ANONYMOUS_NAMESPACE, new CacheDecision.Bypass("session_rejected"), RouteCacheConfig.DISABLED, matching);
        }
        if (quotaOutcome instanceof QuotaOutcome.CustomerBudgetExceeded) {
            return new CacheLookup(ANONYMOUS_NAMESPACE, new CacheDecision.Bypass(CustomerBudgetGate.ERROR_CODE), RouteCacheConfig.DISABLED, matching);
        }
        if (quotaOutcome instanceof QuotaOutcome.IpRateLimited) {
            return new CacheLookup(ANONYMOUS_NAMESPACE, new CacheDecision.Bypass("ip_rate_limited"), RouteCacheConfig.DISABLED, matching);
        }
        if (quotaOutcome instanceof QuotaOutcome.Unauthenticated) {
            return new CacheLookup(ANONYMOUS_NAMESPACE, new CacheDecision.Bypass("unauthenticated"), RouteCacheConfig.DISABLED, matching);
        }
        String namespace = quotaOutcome instanceof QuotaOutcome.Proceed proceed ? proceed.key().keyId() : ANONYMOUS_NAMESPACE;
        if (!routeCache.enabled()) {
            return new CacheLookup(namespace, new CacheDecision.Bypass("route_cache_disabled"), routeCache, matching);
        }
        CacheDecision decision = cachePort.lookup(namespace, domainRequest, matching, noCachePresent);
        CacheLookup lookup = new CacheLookup(namespace, decision, routeCache, matching);
        if (decision instanceof CacheDecision.SemanticHit hit && routeCache.verify().isPresent()) {
            ApiKeyContext key = quotaOutcome instanceof QuotaOutcome.Proceed proceed ? proceed.key() : null;
            return verifyNearMatch(lookup, hit, routeCache.verify().get(), domainRequest, key);
        }
        return lookup;
    }

    /**
     * Issue #111: asks the route's judge whether a semantic near-match answers this request. Only a confirmed
     * near-match is served; a "no", a timeout or an error fails closed to a miss. The judge's call is the caller's,
     * charged and logged like the tier classifier's, and linked in the request log to the request it judged.
     */
    private CacheLookup verifyNearMatch(
            CacheLookup lookup, CacheDecision.SemanticHit hit, RouteCacheConfig.Verify verify, ChatCompletionRequest request, ApiKeyContext key) {
        AtomicReference<BigDecimal> judgeCost = new AtomicReference<>(BigDecimal.ZERO);
        SemanticCacheJudge judge = new SemanticCacheJudge(verify.route(), verify.timeout(),
                question -> askOnBehalfOf(question, key, "cache judge", lookup.entryId(), judgeCost::set));
        long start = System.nanoTime();
        SemanticCacheJudge.Verdict verdict = judge.judge(request, cachedAnswer(hit.responseBodyJson()));
        long latencyMs = elapsedMillis(start);
        metricsPort.recordCacheVerification(request.model(), verdict, Duration.ofMillis(latencyMs));
        CacheDecision decision = verdict.serves()
                ? new CacheDecision.VerifiedSemanticHit(hit.cacheEntryId(), hit.responseBodyJson(), hit.similarity())
                : new CacheDecision.SemanticRejected(hit.cacheEntryId(), hit.similarity());
        return lookup.verified(decision, new CacheVerification(verdict, latencyMs, judgeCost.get()));
    }

    private String cachedAnswer(String responseBodyJson) {
        ChatCompletionResponseDto cached = mapper.responseFromJson(responseBodyJson);
        return cached.choices().isEmpty() || cached.choices().get(0).message() == null
                ? "" : Objects.requireNonNullElse(cached.choices().get(0).message().content(), "");
    }

    private static ResponseEntity<Object> attachCacheVerificationHeaders(ResponseEntity<Object> response, CacheVerification verification) {
        if (verification == null) {
            return response;
        }
        return attachHeader(attachHeader(response, CACHE_VERIFY_MS_HEADER, String.valueOf(verification.latencyMs())),
                CACHE_VERIFY_COST_HEADER, verification.costUsd().toPlainString());
    }

    private PiiScreening<ChatCompletionRequest> screenForPii(QuotaOutcome quotaOutcome, ChatCompletionRequest domainRequest) {
        if (!(quotaOutcome instanceof QuotaOutcome.Proceed proceed)) {
            return new PiiScreening.Passed<>(domainRequest, PiiVault.EMPTY, Map.of());
        }
        PiiPolicy policy = piiPolicyLookupPort.policyFor(proceed.key().keyId());
        PiiScreening<ChatCompletionRequest> screening = PiiShield.screen(domainRequest, policy);
        if (!screening.detections().isEmpty()) {
            metricsPort.recordPiiDetections(screening.detections(), policy.mode());
        }
        return screening;
    }

    /**
     * Issue #31: runs after payload limits (#35), the attachment cap (#6) and the quota
     * reservation (which identifies the key), and before PII screening, so the detector
     * sees the tool output the client sent rather than PII placeholders. Only keyed
     * requests are screened, matching PII.
     */
    private ToolResultScreening screenToolResults(QuotaOutcome quotaOutcome, ChatCompletionRequest domainRequest) {
        if (!(quotaOutcome instanceof QuotaOutcome.Proceed proceed)) {
            return new ToolResultScreening.Passed(Map.of());
        }
        InjectionMode mode = toolResultPolicy.modeFor(proceed.key().keyId());
        PromptInjectionDetectorPort detector = mode == InjectionMode.OFF
                ? injectionDetector
                : injectionDetector.chargedTo(question -> askInjectionClassifier(question.withAttribution(domainRequest.attribution()), proceed.key()));
        ToolResultScreening screening = ToolResultScreener.screen(domainRequest, mode, detector);
        if (!screening.detections().isEmpty()) {
            metricsPort.recordToolResultInjection(screening.detections(), mode);
        }
        return screening;
    }

    /** Issue #31: the injection classifier's call is charged like the tier classifier's; a refusal applies the fail mode. */
    private ProviderResponse askInjectionClassifier(ChatCompletionRequest question, ApiKeyContext key) {
        return chargedClassifierCall(question, key, "tool-result classifier");
    }

    private ResponseEntity<Object> toolResultRejectedResponse(
            QuotaOutcome quotaOutcome, ToolResultScreening.Blocked blocked, ChatCompletionRequest domainRequest, long requestStartNanos) {
        QuotaOutcome.Proceed proceed = (QuotaOutcome.Proceed) quotaOutcome;
        proceed.hold().release();
        long totalMs = elapsedMillis(requestStartNanos);
        recordObservability(proceed.session(), domainRequest, proceed.key(), ServingModel.NONE, "BYPASS", false, null,
                0, 0, totalMs, totalMs, 0, List.of(), "TOOL_RESULT_BLOCKED", "tool_result_rejected");
        var body = new ErrorEnvelopeDto(
                "https://aether.dev/problems/tool_result_rejected", "tool_result_rejected", HttpStatus.BAD_REQUEST.value(),
                "A tool result looks like a prompt injection (" + String.join(", ", new java.util.TreeSet<>(blocked.detections().keySet()))
                        + "); the request was not sent to any provider.",
                "/v1/chat/completions");
        var builder = ResponseEntity.status(HttpStatus.BAD_REQUEST);
        quotaHeader(builder, proceed.allowed());
        return builder.body((Object) body);
    }

    private ResponseEntity<Object> piiBlockedResponse(
            QuotaOutcome quotaOutcome, PiiScreening.Blocked<ChatCompletionRequest> blocked, ChatCompletionRequest domainRequest, long requestStartNanos) {
        QuotaOutcome.Proceed proceed = (QuotaOutcome.Proceed) quotaOutcome;
        proceed.hold().release();
        long totalMs = elapsedMillis(requestStartNanos);
        recordObservability(proceed.session(), domainRequest, proceed.key(), ServingModel.NONE, "BYPASS", false, null,
                0, 0, totalMs, totalMs, 0, List.of(), "PII_BLOCKED", "pii_detected");
        var body = new ErrorEnvelopeDto(
                "https://aether.dev/problems/pii_detected", "pii_detected", HttpStatus.BAD_REQUEST.value(),
                PiiBlockMessage.of(blocked.detections()), "/v1/chat/completions");
        var builder = ResponseEntity.status(HttpStatus.BAD_REQUEST);
        quotaHeader(builder, proceed.allowed());
        return builder.body((Object) body);
    }

    /**
     * Issue #112: a registered prompt is cached on its id, version and variable values; a route with
     * {@code cache.template: true} treats its system prompt as the template. Everything else keeps its full-text key.
     */
    private ChatCompletionRequest withCacheTemplate(ChatCompletionRequest request, PromptVersion prompt, Map<String, String> variables) {
        if (prompt != null) {
            return request.withCacheTemplate(CacheTemplate.registered(prompt.promptId(), prompt.version(), variables));
        }
        return routeCacheFor(request).template() ? request.withCacheTemplate(CacheTemplate.SYSTEM_PROMPT) : request;
    }

    /** Issue #112: redacted text never keys on raw variable values, and never stores them as semantic text. */
    private static ChatCompletionRequest keepTemplateUnlessRedacted(PiiScreening.Passed<ChatCompletionRequest> passed, ChatCompletionRequest original) {
        return passed.detections().isEmpty() ? passed.request().withCacheTemplate(original.cacheTemplate()) : passed.request();
    }

    /** Issue #113: applies the route's opt-in optimisations after PII screening and payload limits, before the cache key. */
    private ChatCompletionRequest optimise(
            ChatCompletionRequest request, AtomicReference<OptimisedRequest> optimisations, OptimizationsApplied receiptLedger) {
        OptimisationSettings settings = routingSource.routeFor(request.model())
                .map(RouteConfig::optimise)
                .orElse(OptimisationSettings.OFF);
        OptimisedRequest result = optimiser.optimise(request, settings);
        result.applied().forEach(step -> {
            metricsPort.recordOptimisation(step.step(), step.tokensSaved());
            receiptLedger.record(step.step());
        });
        optimisations.set(result);
        return result.request();
    }

    private RouteCacheConfig routeCacheFor(ChatCompletionRequest domainRequest) {
        return routingSource.routeFor(domainRequest.model())
                .map(RouteConfig::cache)
                .orElse(RouteCacheConfig.DISABLED);
    }

    private Mono<ResponseEntity<Object>> dispatch(
            RequestInFlight inFlight, QuotaOutcome quotaOutcome, ChatCompletionRequest domainRequest, CacheLookup cacheLookup, long requestStartNanos, PiiVault vault) {
        if (quotaOutcome instanceof QuotaOutcome.Rejected rejected) {
            return Mono.just(quotaRejectedResponse(rejected.rejected(), rejected.session(), domainRequest, requestStartNanos));
        }
        if (quotaOutcome instanceof QuotaOutcome.SessionRejected rejected) {
            return Mono.just(sessionRejectedResponse(rejected, domainRequest, requestStartNanos));
        }
        if (quotaOutcome instanceof QuotaOutcome.IpRateLimited) {
            return Mono.just(ipRateLimitedResponse(domainRequest, requestStartNanos));
        }
        if (quotaOutcome instanceof QuotaOutcome.CustomerBudgetExceeded exceeded) {
            return Mono.just(customerBudgetExceededResponse(exceeded, domainRequest, requestStartNanos));
        }
        if (quotaOutcome instanceof QuotaOutcome.Unauthenticated) {
            return Mono.just(unauthenticatedResponse(domainRequest, requestStartNanos));
        }
        if (quotaOutcome instanceof QuotaOutcome.GivenUp) {
            return Mono.empty();
        }
        ApiKeyContext key = quotaOutcome instanceof QuotaOutcome.Proceed proceed ? proceed.key() : null;
        QuotaDecision.Allowed allowed = quotaOutcome instanceof QuotaOutcome.Proceed proceed ? proceed.allowed() : null;
        long estimatedTokens = quotaOutcome instanceof QuotaOutcome.Proceed proceed ? proceed.estimatedTokens() : 0;
        SessionGate.Check session = switch (quotaOutcome) {
            case QuotaOutcome.Proceed proceed -> proceed.session();
            case QuotaOutcome.Unmetered unmetered -> unmetered.session();
            default -> new SessionGate.Check.NoSession();
        };

        if (cacheLookup.decision() instanceof CacheDecision.ExactHit hit) {
            return cacheHitResponse(inFlight.hold(), session, hit.responseBodyJson(), null, key, allowed, domainRequest, cacheLookup, requestStartNanos, vault);
        }
        if (cacheLookup.decision() instanceof CacheDecision.SemanticHit hit) {
            return cacheHitResponse(inFlight.hold(), session, hit.responseBodyJson(), hit.similarity(), key, allowed, domainRequest, cacheLookup, requestStartNanos, vault);
        }
        if (cacheLookup.decision() instanceof CacheDecision.VerifiedSemanticHit hit) {
            return cacheHitResponse(inFlight.hold(), session, hit.responseBodyJson(), hit.similarity(), key, allowed, domainRequest, cacheLookup, requestStartNanos, vault);
        }
        // Miss or Bypass: no cached response available, dispatch to the provider normally.
        CanaryGuard canary = canaryFor(domainRequest);
        return domainRequest.stream()
                ? streamingResponse(inFlight, session, domainRequest, key, allowed, estimatedTokens, cacheLookup, requestStartNanos, vault, canary)
                : nonStreamingResponse(inFlight, session, domainRequest, key, allowed, cacheLookup, requestStartNanos, vault, canary);
    }

    /** Issue #114: a fresh marker per provider call on a route with {@code canary: flag|block}; cache hits never reach a provider. */
    private CanaryGuard canaryFor(ChatCompletionRequest domainRequest) {
        return routingSource.routeFor(domainRequest.model())
                .map(route -> CanaryGuard.of(route.alias(), route.canary()))
                .orElse(CanaryGuard.OFF);
    }

    private ResponseEntity<Object> customerBudgetExceededResponse(
            QuotaOutcome.CustomerBudgetExceeded exceeded, ChatCompletionRequest domainRequest, long requestStartNanos) {
        var body = new ErrorEnvelopeDto(
                "https://aether.dev/problems/" + CustomerBudgetGate.ERROR_CODE,
                CustomerBudgetGate.ERROR_CODE,
                HttpStatus.TOO_MANY_REQUESTS.value(),
                customerBudgets.exceededMessage(domainRequest.attribution()),
                "/v1/chat/completions");
        long totalMs = elapsedMillis(requestStartNanos);
        recordObservability(exceeded.session(), domainRequest, exceeded.key(), ServingModel.NONE, "BYPASS", false, null,
                0, 0, totalMs, totalMs, 0, List.of(), "CUSTOMER_BUDGET_EXCEEDED", CustomerBudgetGate.ERROR_CODE);
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body((Object) body);
    }

    /** Issue #109: a pessimistic price for the request before routing, on the route's primary model; zero when unpriced. */
    private BigDecimal estimatedCostUsd(ChatCompletionRequest domainRequest, long estimatedTokens) {
        return pricingOfPrimary(domainRequest.model())
                .map(pricing -> CostCalculator.costUsd(pricing, Usage.of(0, (int) Math.min(Integer.MAX_VALUE, estimatedTokens))))
                .orElse(BigDecimal.ZERO);
    }

    private ResponseEntity<Object> sessionRejectedResponse(
            QuotaOutcome.SessionRejected rejected, ChatCompletionRequest domainRequest, long requestStartNanos) {
        String errorCode = rejected.rejection().reason().errorCode();
        var body = new ErrorEnvelopeDto(
                "https://aether.dev/problems/" + errorCode,
                errorCode,
                HttpStatus.TOO_MANY_REQUESTS.value(),
                "Session rejected: " + errorCode,
                "/v1/chat/completions");
        long totalMs = elapsedMillis(requestStartNanos);
        recordObservability(rejected.rejection(), domainRequest, rejected.key(), ServingModel.NONE, "BYPASS", false, null,
                0, 0, totalMs, totalMs, 0, List.of(), "SESSION_REJECTED", errorCode);
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body((Object) body);
    }

    private ResponseEntity<Object> quotaRejectedResponse(
            QuotaDecision.Rejected rejected, SessionGate.Check session, ChatCompletionRequest domainRequest, long requestStartNanos) {
        var body = new ErrorEnvelopeDto(
                "https://aether.dev/problems/quota_exceeded",
                rejected.reason(),
                HttpStatus.TOO_MANY_REQUESTS.value(),
                "Quota exceeded: " + rejected.reason(),
                "/v1/chat/completions");
        long totalMs = elapsedMillis(requestStartNanos);
        recordObservability(session, domainRequest, null, ServingModel.NONE, "BYPASS", false, null,
                0, 0, totalMs, totalMs, 0, List.of(), "QUOTA_EXCEEDED", rejected.reason());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(QUOTA_REMAINING_HEADER, String.valueOf(rejected.remainingMonthlyTokens()))
                .body((Object) body);
    }

    /** F9.5: the anonymous per-IP limit was exceeded - no API key involved at all, so none of {@link #quotaRejectedResponse}'s per-key fields apply. */
    private ResponseEntity<Object> ipRateLimitedResponse(ChatCompletionRequest domainRequest, long requestStartNanos) {
        var body = new ErrorEnvelopeDto(
                "https://aether.dev/problems/ip_rate_limited",
                "ip_rate_limited",
                HttpStatus.TOO_MANY_REQUESTS.value(),
                "Too many unauthenticated requests from this address",
                "/v1/chat/completions");
        long totalMs = elapsedMillis(requestStartNanos);
        recordObservability(new SessionGate.Check.NoSession(), domainRequest, null, ServingModel.NONE, "BYPASS", false, null,
                0, 0, totalMs, totalMs, 0, List.of(), "IP_RATE_LIMITED", "ip_rate_limited");
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body((Object) body);
    }

    /**
     * No usable API key on a gateway that does not serve anonymous
     * traffic. Logged like any other refusal so operators can see
     * unauthenticated attempts building up rather than having them
     * vanish before the request log.
     */
    private ResponseEntity<Object> unauthenticatedResponse(ChatCompletionRequest domainRequest, long requestStartNanos) {
        var body = new ErrorEnvelopeDto(
                "https://aether.dev/problems/unauthenticated",
                "unauthenticated",
                HttpStatus.UNAUTHORIZED.value(),
                "A valid API key is required. Send it as 'Authorization: Bearer <key>'.",
                "/v1/chat/completions");
        long totalMs = elapsedMillis(requestStartNanos);
        recordObservability(new SessionGate.Check.NoSession(), domainRequest, null, ServingModel.NONE, "BYPASS", false, null,
                0, 0, totalMs, totalMs, 0, List.of(), "UNAUTHENTICATED", "unauthenticated");
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .header("WWW-Authenticate", "Bearer realm=\"aether-gateway\"")
                .body((Object) body);
    }

    // ---- Cache hits: F4.8 replay for streaming requests, direct body otherwise ----

    private Mono<ResponseEntity<Object>> cacheHitResponse(
            QuotaHolds.Hold hold, SessionGate.Check session, String responseBodyJson, Double similarity, ApiKeyContext key, QuotaDecision.Allowed allowed,
            ChatCompletionRequest domainRequest, CacheLookup cacheLookup, long requestStartNanos, PiiVault vault) {
        boolean streaming = domainRequest.stream();
        // F4: a cache hit consumed no real provider tokens; reconcile the
        // reservation down to 0 so the cost saving is real, not just
        // avoided latency.
        hold.release();
        ChatCompletionResponseDto dto = PiiResponseRestorer.restore(mapper.responseFromJson(responseBodyJson), vault);
        java.util.Set<RequestParameter> ignored = ignoredByTheCachedAnswer(responseBodyJson, domainRequest);
        String cacheHeaderValue = cacheLookup.decision().headerValue();
        long inputTokens = dto.usage() != null ? dto.usage().promptTokens() : 0;
        long outputTokens = dto.usage() != null ? dto.usage().completionTokens() : 0;
        long totalMs = elapsedMillis(requestStartNanos);
        CostOutcome cost = recordObservability(
                session, domainRequest, key, ServingModel.NONE, cacheHeaderValue, true, similarity,
                Usage.of((int) inputTokens, (int) outputTokens), totalMs, totalMs, NOTHING_CALLED, List.of(),
                "OK", null, null, List.of(), genAiTelemetry::record, cacheLookup.tier(), cacheLookup.entryId());

        if (!streaming) {
            ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                    .header(CACHE_HEADER, cacheHeaderValue)
                    .header(ATTEMPTS_HEADER, String.valueOf(NOTHING_CALLED))
                    .header(COST_HEADER, cost.costUsd().toPlainString());
            if (similarity != null) {
                builder.header(SIMILARITY_HEADER, String.valueOf(similarity));
            }
            ignoredParametersHeader(builder, ignored);
            quotaHeader(builder, allowed);
            sessionCostHeader(builder, cost);
            return Mono.just(builder.body((Object) dto));
        }

        String content = dto.choices().isEmpty() ? "" : dto.choices().get(0).message().content();
        String[] words = content.isEmpty() ? new String[0] : content.split("(?<=\\s)");
        String id = dto.id();

        Flux<ServerSentEvent<String>> body = Flux.fromArray(words)
                .delayElements(STREAM_REPLAY_WORD_DELAY)
                .map(word -> streamChunkEvent(id, dto.model(), word, false))
                .concatWith(Mono.just(streamChunkEvent(id, dto.model(), "", true)))
                .concatWith(Mono.fromSupplier(() -> costSummaryEvent(id, dto.model(), cost, dto.usage() != null ? dto.usage().toDomain() : null)))
                .concatWith(Mono.just(ServerSentEvent.<String>builder("[DONE]").build()));

        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .header(CACHE_HEADER, cacheHeaderValue)
                .header(ATTEMPTS_HEADER, String.valueOf(NOTHING_CALLED))
                .header(COST_HEADER, cost.costUsd().toPlainString())
                .contentType(MediaType.TEXT_EVENT_STREAM);
        if (similarity != null) {
            builder.header(SIMILARITY_HEADER, String.valueOf(similarity));
        }
        ignoredParametersHeader(builder, ignored);
        quotaHeader(builder, allowed);
        sessionCostHeader(builder, cost);
        return Mono.just(builder.body((Object) body));
    }

    private ServerSentEvent<String> streamChunkEvent(String id, String model, String deltaContent, boolean last) {
        var delta = new DeltaDto(deltaContent);
        var choice = new StreamChoiceDto(0, delta, last ? "stop" : null);
        var chunk = new StreamChunkResponseDto(id, "chat.completion.chunk", Instant.now().getEpochSecond(), model, List.of(choice));
        return ServerSentEvent.builder(mapper.toJson(chunk)).build();
    }

    // ---- Cache miss / bypass: normal dispatch to the provider, storing on a genuine Miss only ----

    private Mono<ResponseEntity<Object>> nonStreamingResponse(
            RequestInFlight inFlight, SessionGate.Check session, ChatCompletionRequest domainRequest, ApiKeyContext key, QuotaDecision.Allowed allowed,
            CacheLookup cacheLookup, long requestStartNanos, PiiVault vault, CanaryGuard canary) {
        QuotaHolds.Hold hold = inFlight.hold();
        GenAiTelemetryPort.GenAiSpan span = genAiTelemetry.start("chat", domainRequest.model());
        return WorkToTheEnd.run(virtualThreadScheduler, hold, upstream -> {
            ProviderResponse raw = upstream.call(() -> chatCompletionUseCase.complete(canary.outbound(domainRequest), span),
                    () -> GIVEN_UP_BEFORE_ANY_CALL);
            hold.settle(usageOf(raw).totalTokens());
            CanaryScreened screened = new CanaryScreened(canary.strip(raw), canary.leakedIn(raw));
            if (screened.leaked()) {
                metricsPort.recordCanaryLeak(canary.route(), canary.mode());
            }
            if (screened.blockedBy(canary)) {
                return canaryBlockedResponse(session, (ProviderResponse.Completion) screened.response(), allowed, domainRequest, key, cacheLookup,
                        requestStartNanos, span);
            }
            maybeStore(cacheLookup, domainRequest, screened.response());
            return toResponseEntity(session, screened.response(), allowed, domainRequest, key, cacheLookup, requestStartNanos, vault, span,
                    screened.leaked() ? CanaryGuard.ERROR_CODE : null,
                    upstream.isGivenUp() ? Optional.of(inFlight.cancelledAs()) : Optional.empty());
        });
    }

    /** Issue #114: ends a stream whose output revealed the canary marker in block mode. */
    private static final class CanaryLeakException extends RuntimeException {
        CanaryLeakException() {
            super("The response revealed the system prompt and was withheld", null, false, false);
        }
    }

    /** Issue #114: a provider response, with the canary stripped, and whether it had revealed the marker. */
    private record CanaryScreened(ProviderResponse response, boolean leaked) {
        boolean blockedBy(CanaryGuard canary) {
            return leaked && canary.mode() == CanaryMode.BLOCK;
        }
    }

    /** Issue #114: the response revealed the system prompt; it is replaced by an error, though its tokens are still paid for and logged. */
    private ResponseEntity<Object> canaryBlockedResponse(
            SessionGate.Check session, ProviderResponse.Completion completion, QuotaDecision.Allowed allowed, ChatCompletionRequest domainRequest,
            ApiKeyContext key, CacheLookup cacheLookup, long requestStartNanos, GenAiTelemetryPort.GenAiSpan span) {
        long totalMs = elapsedMillis(requestStartNanos);
        String cacheHeaderValue = cacheLookup.decision().headerValue();
        CostOutcome cost = recordObservability(session, domainRequest, key, ServingModel.of(completion), cacheHeaderValue, false, null,
                completion.response().usage(), totalMs, totalMs, completion.upstreamAttempts(), completion.failoverChain(), "BLOCKED", CanaryGuard.ERROR_CODE,
                completion.response(), finishReasons(completion.response()), span, cacheLookup.tier(), cacheLookup.entryId());
        var body = new ErrorEnvelopeDto(
                "https://aether.dev/problems/" + CanaryGuard.ERROR_CODE, CanaryGuard.ERROR_CODE, HttpStatus.BAD_GATEWAY.value(),
                "The response revealed the system prompt and was withheld", "/v1/chat/completions");
        var builder = ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .header(CACHE_HEADER, cacheHeaderValue)
                .header(CANARY_LEAK_HEADER, "true")
                .header(ATTEMPTS_HEADER, String.valueOf(completion.upstreamAttempts()))
                .header(FAILOVER_CHAIN_HEADER, failoverChainHeader(completion.failoverChain()));
        quotaHeader(builder, allowed);
        sessionCostHeader(builder, cost);
        return builder.body((Object) body);
    }

    /**
     * F4.5/F4.6: only ever stores on a genuine cache Miss (never Bypass) and only ever a successful, non-error completion.
     * A completion carrying tool calls is never stored either: it is a step in an agent loop whose next turn depends on
     * the client actually running the tool, so replaying it is never a safe substitute for asking the model again.
     */
    private void maybeStore(CacheLookup cacheLookup, ChatCompletionRequest domainRequest, ProviderResponse response) {
        if (!CacheDecision.storesResponse(cacheLookup.decision())) {
            return;
        }
        if (response instanceof ProviderResponse.Completion completion && !containsToolCalls(completion.response())) {
            String responseJson = mapper.toCachedJson(mapper.toDto(completion.response()), completion.ignoredParameters());
            cachePort.store(cacheLookup.namespace(), domainRequest, responseJson, cacheLookup.routeCache().ttl(), cacheLookup.matching());
        }
    }

    private static boolean containsToolCalls(ChatCompletionResponse response) {
        return response.choices().stream().anyMatch(choice -> !choice.message().toolCalls().isEmpty());
    }

    /** What a call is charged for: the usage of its answer, or what a provider reported for one it blocked. */
    private static Usage usageOf(ProviderResponse response) {
        return switch (response) {
            case ProviderResponse.Completion completion -> completion.response().usage();
            case ProviderResponse.ProviderError error -> error.usage().orElse(NO_USAGE);
            case ProviderResponse.StreamChunk chunk -> NO_USAGE;
        };
    }

    /** Who charges for an answer it did not give: the provider that ended the request, if it reported usage. */
    private static ServingModel chargedBy(Optional<Usage> usage, Optional<EndedBy> endedBy) {
        return usage.isPresent() ? ServingModel.of(endedBy) : ServingModel.NONE;
    }

    private ResponseEntity<Object> toResponseEntity(
            SessionGate.Check session, ProviderResponse providerResponse, QuotaDecision.Allowed allowed, ChatCompletionRequest domainRequest,
            ApiKeyContext key, CacheLookup cacheLookup, long requestStartNanos, PiiVault vault, GenAiTelemetryPort.GenAiSpan span, String canaryLeak,
            Optional<String> cancelledAs) {
        String cacheHeaderValue = cacheLookup.decision().headerValue();
        long totalMs = elapsedMillis(requestStartNanos);
        return switch (providerResponse) {
            case ProviderResponse.Completion completion -> {
                Usage usage = completion.response().usage();
                CostOutcome cost = recordObservability(
                        session, domainRequest, key, ServingModel.of(completion), cacheHeaderValue, false, null,
                        usage, totalMs, totalMs, completion.upstreamAttempts(), completion.failoverChain(), cancelledAs.isPresent() ? CANCELLED : "OK",
                        cancelledAs.orElse(canaryLeak), completion.response(),
                        finishReasons(completion.response()), span, cacheLookup.tier(), cacheLookup.entryId());
                var builder = ResponseEntity.ok()
                        .header(CACHE_HEADER, cacheHeaderValue)
                        .header(COST_HEADER, cost.costUsd().toPlainString())
                        .header(PROVIDER_CACHE_READ_HEADER, String.valueOf(usage.cacheReadTokens()))
                        .header(PROVIDER_CACHE_WRITE_HEADER, String.valueOf(usage.cacheWriteTokens()))
                        .header(ATTEMPTS_HEADER, String.valueOf(completion.upstreamAttempts()))
                .header(FAILOVER_CHAIN_HEADER, failoverChainHeader(completion.failoverChain()));
                if (cost.unpriced()) {
                    builder.header(UnpricedModels.HEADER, "true");
                }
                if (canaryLeak != null) {
                    builder.header(CANARY_LEAK_HEADER, "true");
                }
                cost.tierSavingsUsd().ifPresent(saved -> builder.header(TIER_SAVINGS_HEADER, saved.toPlainString()));
                ignoredParametersHeader(builder, completion.ignoredParameters());
                if (completion.servedByProvider() != null) {
                    builder.header(PROVIDER_HEADER, completion.servedByProvider());
                }
                quotaHeader(builder, allowed);
                sessionCostHeader(builder, cost);
                yield builder.body((Object) PiiResponseRestorer.restore(mapper.toDto(completion.response()), vault));
            }
            case ProviderResponse.ProviderError error -> {
                var body = new ErrorEnvelopeDto(
                        "https://aether.dev/problems/" + error.errorCode(),
                        error.errorCode(),
                        error.httpStatus(),
                        error.message(),
                        "/v1/chat/completions");
                CostOutcome cost = recordObservability(session, domainRequest, key, chargedBy(error.usage(), error.endedBy()), cacheHeaderValue, false, null,
                        usageOf(error), totalMs, totalMs, error.upstreamAttempts(), error.failoverChain(), cancelledAs.isPresent() ? CANCELLED : "FAILED",
                        cancelledAs.orElse(error.errorCode()), null, List.of(), span, cacheLookup.tier(), cacheLookup.entryId());
                var builder = ResponseEntity.status(error.httpStatus())
                        .header(CACHE_HEADER, cacheHeaderValue)
                        .header(ATTEMPTS_HEADER, String.valueOf(error.upstreamAttempts()))
                .header(FAILOVER_CHAIN_HEADER, failoverChainHeader(error.failoverChain()));
                RetryAfterHeader.add(builder, error.retryAfter());
                quotaHeader(builder, allowed);
                sessionCostHeader(builder, cost);
                yield builder.body((Object) body);
            }
            case ProviderResponse.StreamChunk chunk ->
                    throw new IllegalStateException("Unexpected stream chunk on the non-streaming response path");
        };
    }

    /**
     * Every provider tried, in order, without the retries that
     * X-Aether-Attempts counts. Spring drops a header whose values array is
     * empty, so no chain sends no header.
     */
    private static String[] failoverChainHeader(List<String> failoverChain) {
        return failoverChain.isEmpty() ? new String[0] : new String[] {String.join(",", failoverChain)};
    }

    private static void sessionCostHeader(ResponseEntity.BodyBuilder builder, CostOutcome cost) {
        cost.sessionTotals().ifPresent(totals -> builder.header(SESSION_COST_HEADER, totals.costUsd().toPlainString()));
    }

    private ResponseEntity.BodyBuilder quotaHeader(ResponseEntity.BodyBuilder builder, QuotaDecision.Allowed allowed) {
        if (allowed != null) {
            builder.header(QUOTA_REMAINING_HEADER, String.valueOf(allowed.remainingMonthlyTokens()));
        }
        return builder;
    }

    private Mono<ResponseEntity<Object>> streamingResponse(
            RequestInFlight inFlight, SessionGate.Check session, ChatCompletionRequest domainRequest, ApiKeyContext key, QuotaDecision.Allowed allowed,
            long estimatedTokens, CacheLookup cacheLookup, long requestStartNanos, PiiVault vault, CanaryGuard canary) {
        QuotaHolds.Hold hold = inFlight.hold();
        GenAiTelemetryPort.GenAiSpan span = genAiTelemetry.start("chat", domainRequest.model());
        // Nothing is sent before the subscription below; a refusal arrives as
        // the stream's first signal. Whoever comes first, that signal or the
        // end of a request that never had one, settles the request. For a
        // client that has left by then no provider is called.
        Flow.Publisher<ProviderResponse.StreamChunk> upstream = chatStreamUseCase.stream(canary.outbound(domainRequest), span);
        AtomicBoolean begun = new AtomicBoolean();
        // The response is held until the provider's first signal: a
        // provider that rejects or fails the request before sending
        // anything is answered with its real status as a plain JSON
        // error (as a non-streaming request would be), not a 200 stream
        // or a generic 500. switchOnFirst must not cancel the source when
        // the response Mono completes - the body subscribes to it later.
        return Flux.defer(() -> inFlight.isOver() ? Flux.<ProviderResponse.StreamChunk>empty() : JdkFlowAdapter.flowPublisherToFlux(upstream))
                .<ResponseEntity<Object>>switchOnFirst((first, chunks) -> {
                    boolean notAskedFor = first.isOnComplete() && inFlight.isOver();
                    if (notAskedFor || !begun.compareAndSet(false, true)) {
                        return Mono.empty();
                    }
                    try {
                        StreamAttribution attribution = attributionOf(upstream);
                        return first.isOnError()
                                ? WorkToTheEnd.run(virtualThreadScheduler, () -> streamFailedBeforeFirstChunk(
                                        inFlight, session, asStreamFailure(first.getThrowable()), attribution, domainRequest, key, allowed, cacheLookup, requestStartNanos, span))
                                : Mono.just(streamingBody(inFlight, session, chunks, attribution, domainRequest, key, allowed, estimatedTokens, cacheLookup,
                                        requestStartNanos, vault, span, canary));
                    } catch (RuntimeException | Error e) {
                        hold.releaseSoon();
                        throw e;
                    }
                }, false)
                .singleOrEmpty()
                .doFinally(signal -> {
                    if (begun.compareAndSet(false, true)) {
                        hold.releaseSoon();
                        if (signal == SignalType.CANCEL || inFlight.isOver()) {
                            RequestInFlight.offTheEventLoop(() -> streamAbandonedBeforeFirstChunk(
                                    inFlight, session, givenUpAttributionOf(upstream), domainRequest, key, cacheLookup, requestStartNanos, span));
                        }
                    }
                });
    }

    /** Its client went away before the provider had sent anything: nothing was used that anyone knows of, so nothing is charged. */
    private void streamAbandonedBeforeFirstChunk(
            RequestInFlight inFlight, SessionGate.Check session, StreamAttribution attribution, ChatCompletionRequest domainRequest, ApiKeyContext key,
            CacheLookup cacheLookup, long requestStartNanos, GenAiTelemetryPort.GenAiSpan span) {
        long totalMs = elapsedMillis(requestStartNanos);
        recordObservability(session, domainRequest, key, ServingModel.NONE, cacheLookup.decision().headerValue(), false, null,
                NO_USAGE, totalMs, totalMs, attribution.upstreamAttempts(), attribution.failoverChain(), CANCELLED, inFlight.cancelledAs(), null,
                List.of(), span, cacheLookup.tier(), cacheLookup.entryId());
    }

    /**
     * What a stream that failed before its first chunk is answered with
     * when its adapter threw instead of reporting a provider failure: a
     * request it cannot accept is the client's error, as it is for a call
     * that is not streamed; anything else is a fault of the adapter, whose
     * message is for the operator's log and not for the client.
     */
    private static ProviderStreamException asStreamFailure(Throwable failure) {
        return switch (failure) {
            case ProviderStreamException reported -> reported;
            case ToolsNotSupportedException refused -> new ProviderStreamException(
                    HttpStatus.BAD_REQUEST.value(), ToolsNotSupportedException.ERROR_CODE, refused.getMessage(), false);
            case IllegalArgumentException refused -> new ProviderStreamException(
                    HttpStatus.BAD_REQUEST.value(), "invalid_request", refused.getMessage(), false);
            default -> {
                log.error("A stream failed before its first chunk with an unexpected exception", failure);
                yield new ProviderStreamException(HttpStatus.INTERNAL_SERVER_ERROR.value(), "internal_error",
                        "The stream failed before it began because of an unexpected error in the gateway", false);
            }
        };
    }

    /**
     * Read once the stream's first signal has arrived, by which point a
     * routed stream has settled on its provider (see AttributedStream).
     */
    private static StreamAttribution attributionOf(Flow.Publisher<ProviderResponse.StreamChunk> upstream) {
        return upstream instanceof AttributedStream routed
                ? routed.attribution().orElse(UNATTRIBUTED_STREAM)
                : UNATTRIBUTED_STREAM;
    }

    /** What was tried before the client went away: a routed stream that says nothing has called nobody. */
    private static StreamAttribution givenUpAttributionOf(Flow.Publisher<ProviderResponse.StreamChunk> upstream) {
        return upstream instanceof AttributedStream routed
                ? routed.attribution().orElse(NOTHING_TRIED)
                : UNATTRIBUTED_STREAM;
    }

    private ResponseEntity<Object> streamFailedBeforeFirstChunk(
            RequestInFlight inFlight, SessionGate.Check session, ProviderStreamException failure, StreamAttribution attribution, ChatCompletionRequest domainRequest, ApiKeyContext key,
            QuotaDecision.Allowed allowed, CacheLookup cacheLookup, long requestStartNanos, GenAiTelemetryPort.GenAiSpan span) {
        boolean clientGone = inFlight.isOver();
        Usage usage = failure.usage().orElse(NO_USAGE);
        inFlight.hold().settle(usage.totalTokens());
        long totalMs = elapsedMillis(requestStartNanos);
        String cacheHeaderValue = cacheLookup.decision().headerValue();
        CostOutcome cost = recordObservability(session, domainRequest, key, chargedBy(failure.usage(), attribution.endedBy()), cacheHeaderValue, false, null,
                usage, totalMs, totalMs, attribution.upstreamAttempts(), attribution.failoverChain(), clientGone ? CANCELLED : "FAILED",
                clientGone ? inFlight.cancelledAs() : failure.errorCode(), null, List.of(), span, cacheLookup.tier(), cacheLookup.entryId());
        var body = new ErrorEnvelopeDto(
                "https://aether.dev/problems/" + failure.errorCode(),
                failure.errorCode(),
                failure.httpStatus(),
                failure.getMessage(),
                "/v1/chat/completions");
        var builder = ResponseEntity.status(failure.httpStatus())
                .header(CACHE_HEADER, cacheHeaderValue)
                .header(ATTEMPTS_HEADER, String.valueOf(attribution.upstreamAttempts()))
                .header(FAILOVER_CHAIN_HEADER, failoverChainHeader(attribution.failoverChain()))
                .contentType(MediaType.APPLICATION_JSON);
        RetryAfterHeader.add(builder, failure.retryAfter());
        quotaHeader(builder, allowed);
        sessionCostHeader(builder, cost);
        return builder.body((Object) body);
    }

    private ResponseEntity<Object> streamingBody(
            RequestInFlight inFlight, SessionGate.Check session, Flux<ProviderResponse.StreamChunk> chunks, StreamAttribution attribution, ChatCompletionRequest domainRequest, ApiKeyContext key,
            QuotaDecision.Allowed allowed, long estimatedTokens, CacheLookup cacheLookup, long requestStartNanos, PiiVault vault,
            GenAiTelemetryPort.GenAiSpan span, CanaryGuard canary) {
        AtomicReference<String> finishReason = new AtomicReference<>();
        Canary.Scanner canaryScanner = canary.scanner();
        AtomicBoolean canaryLeaked = new AtomicBoolean(false);
        boolean canaryBlocks = canary.mode() == CanaryMode.BLOCK;
        AtomicInteger chunksSent = new AtomicInteger(0);
        StringBuilder accumulated = new StringBuilder();
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicBoolean sawError = new AtomicBoolean(false);
        AtomicLong ttfbNanos = new AtomicLong(-1);
        AtomicBoolean sawToolCall = new AtomicBoolean(false);
        AtomicReference<Usage> reportedUsage = new AtomicReference<>();
        String streamId = "aether-" + UUID.randomUUID();
        metricsPort.streamStarted();
        String chunkModel = Optional.ofNullable(servingOn(domainRequest.model(), ServingModel.of(attribution)).model())
                .orElse(domainRequest.model());

        // Settled and logged once: by the summary of a stream that was
        // read to its end, or else by whatever ended it.
        AtomicBoolean ended = new AtomicBoolean();
        Supplier<StreamTokens> tokens = () -> StreamTokens.of(reportedUsage.get(), estimatedTokens);
        Function<String, CostOutcome> record = status -> {
            long totalMs = elapsedMillis(requestStartNanos);
            long ttfbMs = ttfbNanos.get() < 0 ? totalMs : (ttfbNanos.get() - requestStartNanos) / 1_000_000;
            return recordObservability(session, domainRequest, key, ServingModel.of(attribution), cacheLookup.decision().headerValue(), false, null,
                    tokens.get().usage(), ttfbMs, totalMs, attribution.upstreamAttempts(), attribution.failoverChain(), status,
                    canaryLeaked.get() ? CanaryGuard.ERROR_CODE : CANCELLED.equals(status) ? inFlight.cancelledAs() : null, null,
                    Optional.ofNullable(finishReason.get()).map(List::of).orElse(List.of()), span, cacheLookup.tier(), cacheLookup.entryId());
        };

        Supplier<String> endedAs = () -> cancelled.get() || inFlight.isOver() ? CANCELLED
                : canaryLeaked.get() && canaryBlocks ? "BLOCKED" : sawError.get() ? "FAILED" : "OK";
        // The reader of the error may ask again at once, so by then the slot is free.
        Function<StreamErrorEventDto.Error, Mono<ServerSentEvent<String>>> endWithError = error -> WorkToTheEnd.run(virtualThreadScheduler, () -> {
            if (ended.compareAndSet(false, true)) {
                try {
                    record.apply(endedAs.get());
                } catch (RuntimeException e) {
                    log.warn("Could not record a stream for model {} that failed", domainRequest.model(), e);
                } finally {
                    inFlight.hold().settle(tokens.get().total());
                }
            }
            return ServerSentEvent.builder(mapper.toJson(new StreamErrorEventDto(error))).build();
        });

        Flux<ServerSentEvent<String>> body = chunks
                // Issue #114: scanned incrementally, so a marker split across chunks is still found; in block mode the
                // chunk that completes it is never sent and the stream ends with an error event instead.
                .concatMap(chunk -> {
                    if (canaryScanner == null || canaryLeaked.get() || !canaryScanner.feed(chunk.deltaContent())) {
                        return Flux.just(chunk);
                    }
                    canaryLeaked.set(true);
                    metricsPort.recordCanaryLeak(canary.route(), canary.mode());
                    return canaryBlocks ? Flux.<ProviderResponse.StreamChunk>error(new CanaryLeakException()) : Flux.just(chunk);
                })
                .doOnNext(chunk -> {
                    chunksSent.incrementAndGet();
                    if (!chunk.toolCallDeltas().isEmpty()) {
                        sawToolCall.set(true);
                    }
                    if (chunk.usage() != null) {
                        reportedUsage.set(chunk.usage());
                    }
                    if (chunk.finishReason() != null) {
                        finishReason.set(chunk.finishReason());
                    }
                    accumulated.append(chunk.deltaContent());
                    ttfbNanos.compareAndSet(-1, System.nanoTime());
                })
                .doOnError(e -> sawError.set(true))
                .doOnError(ProviderStreamException.class, failure -> failure.usage().ifPresent(reportedUsage::set))
                .transform(upstreamChunks -> PiiResponseRestorer.restore(upstreamChunks, vault))
                .map(chunk -> toSseEvent(chunk, chunkModel))
                .concatWith(WorkToTheEnd.run(virtualThreadScheduler, () -> {
                    if (!ended.compareAndSet(false, true)) {
                        return null;
                    }
                    // Charged to the customer's budget before the hold on it is released, so that one of them always counts.
                    try {
                        return costSummaryEvent(streamId, chunkModel, record.apply("OK"), reportedUsage.get());
                    } finally {
                        inFlight.hold().settle(tokens.get().total());
                    }
                }))
                .concatWith(Mono.just(ServerSentEvent.<String>builder("[DONE]").build()))
                // Headers are already sent mid-stream, so the failure is
                // reported the way OpenAI's SDKs expect: a final data
                // event carrying an "error" object, and no [DONE].
                .onErrorResume(ProviderStreamException.class, failure -> endWithError.apply(
                        new StreamErrorEventDto.Error(failure.getMessage(), failure.errorCode(), failure.httpStatus())))
                .onErrorResume(CanaryLeakException.class, leak -> endWithError.apply(
                        new StreamErrorEventDto.Error(leak.getMessage(), CanaryGuard.ERROR_CODE, HttpStatus.BAD_GATEWAY.value())))
                .doOnCancel(() -> {
                    cancelled.set(true);
                    log.info("Stream for model {} cancelled by client after {} chunks", domainRequest.model(), chunksSent.get());
                })
                // Cost, the request log, metrics and the quota
                // reconciliation all use the usage the provider reported
                // on its last chunk, or with the block of an answer its
                // content filter stopped. A stream that never got that far
                // (cancelled by the client, F1.5, or failed mid-way), or
                // whose provider reports no usage, falls back to the
                // pre-request estimate. Either way the reservation is
                // settled now rather than left to its 5-minute TTL, and
                // the concurrency slot is always freed.
                .doFinally(signal -> {
                    boolean unrecorded = ended.compareAndSet(false, true);
                    if (unrecorded) {
                        inFlight.hold().settleSoon(tokens.get().total());
                    }
                    metricsPort.streamEnded();
                    String status = endedAs.get();
                    // F4.6: never cache a cancelled stream or one that errored.
                    boolean store = CacheDecision.storesResponse(cacheLookup.decision()) && !cancelled.get() && !sawError.get() && !sawToolCall.get()
                            && chunksSent.get() > 0;
                    RequestInFlight.offTheEventLoop(() -> {
                        if (unrecorded) {
                            record.apply(status);
                        }
                        if (store) {
                            storeStreamedResponse(cacheLookup, domainRequest, streamId, canary.strip(accumulated.toString()), reportedUsage.get(),
                                    attribution.ignoredParameters());
                        }
                    });
                });

        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .header(CACHE_HEADER, cacheLookup.decision().headerValue())
                .header(ATTEMPTS_HEADER, String.valueOf(attribution.upstreamAttempts()))
                .header(FAILOVER_CHAIN_HEADER, failoverChainHeader(attribution.failoverChain()))
                .contentType(MediaType.TEXT_EVENT_STREAM);
        ignoredParametersHeader(builder, attribution.ignoredParameters());
        if (attribution.servedByProvider() != null) {
            builder.header(PROVIDER_HEADER, attribution.servedByProvider());
        }
        quotaHeader(builder, allowed);
        return builder.body((Object) inFlight.streamed(body));
    }

    /**
     * A stream's token counts: the provider's own when it reported them,
     * otherwise the pre-request estimate, all of it counted as output as
     * it always has been (the estimate is not split by direction).
     */
    private record StreamTokens(Usage usage) {
        static StreamTokens of(Usage reported, long estimatedTokens) {
            return new StreamTokens(reported != null ? reported : Usage.of(0, (int) estimatedTokens));
        }

        long total() {
            return usage.totalTokens();
        }
    }

    private void storeStreamedResponse(
            CacheLookup cacheLookup, ChatCompletionRequest domainRequest, String streamId, String fullContent, Usage reportedUsage,
            java.util.Set<RequestParameter> ignoredParameters) {
        var message = new ChatMessageDto("assistant", fullContent);
        var choice = new ChoiceDto(0, message, "stop");
        // A later hit's savings are valued at this usage, so a provider
        // that reported none is stored as zero rather than an estimate.
        var usage = reportedUsage != null
                ? new UsageDto(reportedUsage.promptTokens(), reportedUsage.completionTokens(), reportedUsage.totalTokens())
                : new UsageDto(0, 0, 0);
        var dto = new ChatCompletionResponseDto(
                streamId, "chat.completion", Instant.now().getEpochSecond(), domainRequest.model(), List.of(choice), usage);
        cachePort.store(cacheLookup.namespace(), domainRequest, mapper.toCachedJson(dto, ignoredParameters), cacheLookup.routeCache().ttl(), cacheLookup.matching());
    }

    private ServerSentEvent<String> costSummaryEvent(String streamId, String model, CostOutcome cost, Usage reportedUsage) {
        Usage usage = reportedUsage != null ? reportedUsage : Usage.of(0, 0);
        var aether = new AetherUsageDto(
                cost.costUsd(),
                cost.sessionTotals().map(SessionTotals::costUsd).orElse(null),
                usage.cacheReadTokens(),
                usage.cacheWriteTokens(),
                cost.tierSavingsUsd().orElse(null));
        var chunk = new StreamChunkResponseDto(streamId, "chat.completion.chunk", Instant.now().getEpochSecond(), model, List.of(),
                reportedUsage != null ? ChatCompletionDtoMapper.toDto(reportedUsage) : null, aether);
        return ServerSentEvent.builder(mapper.toJson(chunk)).build();
    }

    private ServerSentEvent<String> toSseEvent(ProviderResponse.StreamChunk chunk, String model) {
        return ServerSentEvent.builder(mapper.toJson(mapper.toDto(chunk, model))).build();
    }

    // ---- F6.1/F6.2/F6.3/F6.4: metrics + async request log, shared by every terminal outcome above ----

    /** {@code tierSavingsUsd} (issue #28) is present only for a request a tiered route sent to a provider. */
    private record CostOutcome(
            BigDecimal costUsd, BigDecimal savedUsd, Optional<SessionTotals> sessionTotals, boolean unpriced,
            Optional<BigDecimal> tierSavingsUsd) {
    }

    /**
     * The single place every request outcome (quota-rejected, cache hit,
     * provider success, provider failure, streamed OK/CANCELLED/FAILED)
     * funnels through to emit both the Micrometer metrics (F6.1) and the
     * async request log entry (F6.2). Returns the computed cost/savings
     * split so callers can also surface {@code X-Aether-Cost-USD}
     * without recomputing it.
     */
    private CostOutcome recordObservability(
            SessionGate.Check session, ChatCompletionRequest domainRequest, ApiKeyContext key, ServingModel servedBy,
            String cacheOutcomeLabel, boolean isCacheHit, Double similarity,
            long inputTokens, long outputTokens, long ttfbMs, long totalMs,
            int upstreamAttempts, List<String> failoverChain, String status, String errorCode) {
        return recordObservability(session, domainRequest, key, servedBy, cacheOutcomeLabel, isCacheHit, similarity,
                Usage.of((int) inputTokens, (int) outputTokens), ttfbMs, totalMs, upstreamAttempts, failoverChain, status, errorCode, null,
                List.of(), genAiTelemetry::record, Optional.empty(), UUID.randomUUID());
    }

    private CostOutcome recordObservability(
            SessionGate.Check session, ChatCompletionRequest domainRequest, ApiKeyContext key, ServingModel servedBy,
            String cacheOutcomeLabel, boolean isCacheHit, Double similarity,
            Usage usage, long ttfbMs, long totalMs,
            int upstreamAttempts, List<String> failoverChain, String status, String errorCode,
            ChatCompletionResponse response, List<String> finishReasons, GenAiTelemetryPort.GenAiSpan span,
            Optional<RouteSelection> tier, UUID entryId) {
        String routeAlias = tier.map(RouteSelection::routeAlias).orElse(domainRequest.model());
        long inputTokens = usage.promptTokens();
        long outputTokens = usage.completionTokens();

        String servedByProvider = servedBy.provider();
        ServingModel priced = servingOn(domainRequest.model(), servedBy);
        String upstreamModel = Optional.ofNullable(priced.model()).orElse(domainRequest.model());
        ModelPricing pricing = pricingOf(priced, domainRequest.model());
        BigDecimal amount = pricing != null ? CostCalculator.costUsd(pricing, usage) : BigDecimal.ZERO;
        BigDecimal providerCacheSavedUsd = pricing != null ? CostCalculator.providerCacheSavingsUsd(pricing, usage) : BigDecimal.ZERO;
        BigDecimal costUsd = isCacheHit ? BigDecimal.ZERO : amount;
        BigDecimal savedUsd = isCacheHit ? amount : BigDecimal.ZERO;
        // For a cache hit, servedByProvider is null (no provider call
        // happened); tag the log/metric with whichever provider's price
        // was actually used to compute the savings estimate, so "top
        // keys by cost" / spend-avoided panels attribute correctly
        // instead of grouping every cache hit under "unknown".
        String attributedProvider = servedByProvider != null ? servedByProvider : (pricing != null ? pricing.provider() : null);
        boolean unpriced = servedByProvider != null && pricing == null && !isCacheHit;
        if (unpriced) {
            unpricedModels.served(servedByProvider, upstreamModel);
        }

        UUID apiKeyId = key != null ? UUID.fromString(key.keyId()) : ANONYMOUS_API_KEY_ID;
        String apiKeyTag = key != null ? key.keyId() : ANONYMOUS_NAMESPACE;

        Optional<BigDecimal> tierSavingsUsd = isCacheHit ? Optional.empty() : recordTierSavings(tier, costUsd, usage);
        RequestLogEntry entry = new RequestLogEntry(
                entryId, apiKeyId, null, routeAlias, attributedProvider, upstreamModel,
                null, null, domainRequest.stream(), cacheOutcomeLabel, similarity,
                (int) inputTokens, (int) outputTokens, costUsd, savedUsd,
                (int) ttfbMs, (int) totalMs, upstreamAttempts, failoverChain,
                status, errorCode, Instant.now(),
                session.sessionIdIfAny().map(SessionId::value).orElse(null),
                SessionGate.toolCallNames(domainRequest.messages()),
                tier.flatMap(RouteSelection::tierDecision).map(d -> d.effective().label()).orElse(null),
                tier.flatMap(RouteSelection::tierDecision).map(d -> d.classified().label()).orElse(null),
                tier.map(RouteSelection::abArm).orElse(null))
                .withAttribution(domainRequest.attribution().customerId(), domainRequest.attribution().featureId())
                .withTierSavings(tierSavingsUsd.orElse(null))
                .withToolResultFlags(domainRequest.toolResultFlags());
        requestLogPort.log(entry);
        if (key != null && spendAnomalyMonitor != null) {
            spendAnomalyMonitor.record(key.keyId(), costUsd);
        }
        customerBudgets.charge(key != null ? key.keyId() : null, domainRequest.attribution(), costUsd);
        if (domainRequest.attribution().featureId() != null) {
            metricsPort.recordFeatureRequest(domainRequest.attribution().featureId(), costUsd.doubleValue());
        }
        auditExport.export(entry, new RequestContent(inputContent(domainRequest), outputContent(response)));

        metricsPort.recordRequest(new RequestMetrics(
                attributedProvider, upstreamModel, routeAlias, apiKeyTag,
                cacheOutcomeLabel, status, totalMs, inputTokens, outputTokens, costUsd.doubleValue(), savedUsd.doubleValue(),
                usage.cacheWriteTokens(), usage.cacheReadTokens(), providerCacheSavedUsd.doubleValue()));

        span.end(new GenAiOperation(
                "chat", attributedProvider, domainRequest.model(), response != null ? response.model() : null,
                inputTokens, outputTokens, finishReasons, domainRequest.temperature(), domainRequest.options().maxTokens(),
                costUsd, cacheOutcomeLabel, upstreamAttempts, failoverChain, status, totalMs,
                inputContent(domainRequest), outputContent(response)));

        return new CostOutcome(costUsd, savedUsd, sessionGate.record(session, inputTokens + outputTokens, costUsd), unpriced, tierSavingsUsd);
    }

    /** Issue #28: what the request would have cost on the strong tier's primary model, less what it did cost. */
    private Optional<BigDecimal> recordTierSavings(Optional<RouteSelection> tier, BigDecimal costUsd, Usage usage) {
        return tier.flatMap(selection -> selection.tierDecision().map(decision -> {
            String strongAlias = routingSource.routeFor(selection.routeAlias())
                    .flatMap(RouteConfig::tiering)
                    .map(TierPolicy::strongAlias)
                    .orElse(decision.targetAlias());
            Optional<BigDecimal> strongCostUsd = pricingOfPrimary(strongAlias)
                    .map(pricing -> CostCalculator.costUsd(pricing, usage));
            BigDecimal saved = TierSavings.estimate(decision, costUsd, strongCostUsd);
            tierSavingsLedger.record(selection.routeAlias(), decision.effective(), costUsd, saved);
            metricsPort.recordTierSavings(selection.routeAlias(), saved.doubleValue());
            return saved;
        }));
    }

    /**
     * Whose price applies: the attempt that served the request, or - for a
     * cache hit, where no provider call happened and the stored response
     * carries no attribution - the route's primary (first) member, as a
     * defensible stand-in for "what this would have cost had it gone to
     * the provider" (F4.9/F6.4).
     */
    private ServingModel servingOn(String routeAlias, ServingModel servedBy) {
        return servedBy.on(routingSource.routeFor(routeAlias));
    }

    private ModelPricing pricingOf(ServingModel serving, String routeAlias) {
        return serving.pricing(costModelPort, routeAlias, routingSource.routeFor(routeAlias)).orElse(null);
    }

    private Optional<ModelPricing> pricingOfPrimary(String routeAlias) {
        return Optional.ofNullable(pricingOf(servingOn(routeAlias, ServingModel.NONE), routeAlias));
    }

    private static List<String> finishReasons(ChatCompletionResponse response) {
        if (response == null) {
            return List.of();
        }
        return response.choices().stream().map(ChatCompletionChoice::finishReason).filter(java.util.Objects::nonNull).toList();
    }

    private static String inputContent(ChatCompletionRequest request) {
        return request.messages().stream().map(m -> m.role() + ": " + m.content()).collect(java.util.stream.Collectors.joining("\n"));
    }

    private static String outputContent(ChatCompletionResponse response) {
        if (response == null) {
            return null;
        }
        return response.choices().stream().map(c -> c.message() == null ? "" : String.valueOf(c.message().content()))
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    private long elapsedMillis(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
