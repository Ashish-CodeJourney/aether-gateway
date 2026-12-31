package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CostCalculator;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.GenAiOperation;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.InvalidAttributionException;
import com.aether.gateway.core.domain.RequestAttribution;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RequestMetrics;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.core.domain.pii.PiiScreening;
import com.aether.gateway.core.domain.pii.PiiShield;
import com.aether.gateway.core.domain.audit.RequestContent;
import com.aether.gateway.core.port.AuditExportPort;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.GenAiTelemetryPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.PiiPolicyLookupPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.proxy.web.EmbeddingsDtoMapper.InvalidEmbeddingRequestException;
import com.aether.gateway.proxy.web.RequestAdmission.Admission;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * OpenAI-compatible {@code POST /v1/embeddings}: same authentication,
 * quota and provider-chain failover as chat, with the reservation sized
 * to the estimated input tokens (an embedding has no output tokens).
 *
 * <p>Deliberately no cache: an embedding is cheap, deterministic per
 * model, and typically requested once per document by an indexing job,
 * so a cache would mostly hold vectors nobody asks for twice, and the
 * existing semantic cache is keyed on chat messages anyway.
 */
@RestController
public class EmbeddingsController {

    private static final String PROVIDER_HEADER = "X-Aether-Provider";
    private static final String ATTEMPTS_HEADER = "X-Aether-Attempts";
    private static final String COST_HEADER = "X-Aether-Cost-USD";
    private static final String QUOTA_REMAINING_HEADER = "X-Aether-Quota-Remaining";
    private static final UUID ANONYMOUS_API_KEY_ID = UUID.fromString("00000000-0000-0000-0000-000000000000");
    private static final String ANONYMOUS_TAG = "anonymous";
    private static final String NO_CACHE = "BYPASS";
    private static final EmbeddingOutcome GIVEN_UP_BEFORE_ANY_CALL = new EmbeddingOutcome.Failure(new ProviderResponse.ProviderError(
            ExchangeEnd.REQUEST_CANCELLED, "The request was cancelled before a provider was called", 499, false, 0, List.of(), 0));

    private final EmbeddingUseCase embeddingUseCase;
    private final RequestAdmission requestAdmission;
    private final PiiPolicyLookupPort piiPolicyLookupPort;
    private final MetricsPort metricsPort;
    private final UnpricedModels unpricedModels;
    private final RequestLogPort requestLogPort;
    private final CostModelPort costModelPort;
    private final Scheduler virtualThreadScheduler;
    private final GenAiTelemetryPort genAiTelemetry;
    private final AuditExportPort auditExport;

    public EmbeddingsController(
            EmbeddingUseCase embeddingUseCase,
            RequestAdmission requestAdmission,
            PiiPolicyLookupPort piiPolicyLookupPort,
            MetricsPort metricsPort,
            RequestLogPort requestLogPort,
            CostModelPort costModelPort,
            Scheduler virtualThreadScheduler,
            GenAiTelemetryPort genAiTelemetry) {
        this(embeddingUseCase, requestAdmission, piiPolicyLookupPort, metricsPort, requestLogPort, costModelPort,
                virtualThreadScheduler, genAiTelemetry, AuditExportPort.NOOP);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public EmbeddingsController(
            EmbeddingUseCase embeddingUseCase,
            RequestAdmission requestAdmission,
            PiiPolicyLookupPort piiPolicyLookupPort,
            MetricsPort metricsPort,
            RequestLogPort requestLogPort,
            CostModelPort costModelPort,
            Scheduler virtualThreadScheduler,
            GenAiTelemetryPort genAiTelemetry,
            AuditExportPort auditExport) {
        this.auditExport = auditExport;
        this.embeddingUseCase = embeddingUseCase;
        this.requestAdmission = requestAdmission;
        this.piiPolicyLookupPort = piiPolicyLookupPort;
        this.metricsPort = metricsPort;
        this.unpricedModels = new UnpricedModels(metricsPort);
        this.requestLogPort = requestLogPort;
        this.costModelPort = costModelPort;
        this.virtualThreadScheduler = virtualThreadScheduler;
        this.genAiTelemetry = genAiTelemetry;
    }

    private ClientIpResolver clientIpResolver = new ClientIpResolver(List.of());
    private com.aether.gateway.core.port.PolicyPort policies = com.aether.gateway.core.port.PolicyPort.NONE;
    private com.aether.gateway.router.routing.RoutingSource routingSource;

    /** Issue #32: the same policies.yaml rules chat completions obey; providers and models come from the embedding route's chain. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPolicies(com.aether.gateway.core.port.PolicyPort policies, com.aether.gateway.router.routing.RoutingSource routingSource) {
        this.policies = policies;
        this.routingSource = routingSource;
    }

    private record Outcome(String provider, String model, long inputTokens, BigDecimal costUsd, int attempts,
                           List<String> failoverChain, String status, String errorCode) {
    }

    @PostMapping("/v1/embeddings")
    public Mono<ResponseEntity<Object>> embed(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody EmbeddingsRequestDto requestDto,
            ServerHttpRequest httpRequest) {
        long startNanos = System.nanoTime();
        String clientIp = clientIp(httpRequest);
        return Mono.deferContextual(context -> {
                    ExchangeEnd exchange = ExchangeEnd.of(context);
                    QuotaHolds.Hold hold = requestAdmission.open();
                    return WorkToTheEnd.run(virtualThreadScheduler, hold,
                            upstream -> handle(exchange, hold, upstream, authorization, clientIp, requestDto, attributionOf(httpRequest), startNanos));
                })
                .onErrorResume(InvalidAttributionException.class,
                        e -> Mono.just(error(400, InvalidAttributionException.ERROR_CODE, e.getMessage(), null)))
                .onErrorResume(InvalidEmbeddingRequestException.class,
                        e -> Mono.just(error(400, "invalid_request", e.getMessage(), e.param)))
                .onErrorResume(IllegalArgumentException.class,
                        e -> Mono.just(error(400, "invalid_request", e.getMessage(), null)));
    }

    private static RequestAttribution attributionOf(ServerHttpRequest httpRequest) {
        return RequestAttribution.fromHeaders(
                httpRequest.getHeaders().getFirst(RequestAttribution.CUSTOMER_HEADER),
                httpRequest.getHeaders().getFirst(RequestAttribution.FEATURE_HEADER));
    }

    private ResponseEntity<Object> handle(
            ExchangeEnd exchange, QuotaHolds.Hold hold, WorkToTheEnd.Upstream upstream, String authorization, String clientIp, EmbeddingsRequestDto dto, RequestAttribution attribution, long startNanos) {
        EmbeddingRequest received = EmbeddingsDtoMapper.toDomain(dto);
        Admission admission = requestAdmission.admit(hold, authorization, clientIp, received.estimatedPromptTokens(), attribution, BigDecimal.ZERO);
        EmbeddingRequest request = received;
        if (admission instanceof Admission.Refused refused) {
            record(request, attribution, admission, new Outcome(null, request.model(), 0, BigDecimal.ZERO, 0, List.of(),
                    refusalStatus(refused), refused.code()), startNanos);
            return refusal(refused);
        }
        if (admission instanceof Admission.GivenUp) {
            record(request, attribution, admission, new Outcome(null, request.model(), 0, BigDecimal.ZERO, 0, List.of(),
                    "CANCELLED", exchange.cancelledAs()), startNanos);
            return error(499, ExchangeEnd.REQUEST_CANCELLED, "The client closed the request", null);
        }
        String policyDryRunRule = null;
        if (admission instanceof Admission.Admitted admitted) {
            var policyRequest = PolicyRequests.forRoute(Optional.of(admitted.key()), received.model(),
                    routingSource == null ? Optional.empty() : routingSource.routeFor(received.model()), null, null, null);
            var decision = PolicyRequests.evaluateAndRecord(policies.current(), policyRequest, Optional.of(admitted.key()), metricsPort);
            if (decision instanceof com.aether.gateway.core.domain.policy.PolicyDecision.Denied denied) {
                requestAdmission.settle(admission, 0);
                record(received, attribution, admission, new Outcome(null, received.model(), 0, BigDecimal.ZERO, 0, List.of(),
                        "POLICY_DENIED", "policy_denied"), startNanos);
                return ResponseEntity.status(403).header("X-Aether-Policy-Rule", denied.ruleId())
                        .body(EmbeddingsErrorDto.of(403, "policy_denied",
                                "Denied by policy rule '" + denied.ruleId() + "': " + denied.reason(), "model"));
            }
            if (decision instanceof com.aether.gateway.core.domain.policy.PolicyDecision.WouldDeny wouldDeny) {
                policyDryRunRule = wouldDeny.ruleId();
            }
            PiiPolicy policy = piiPolicyLookupPort.policyFor(admitted.key().keyId());
            PiiScreening<EmbeddingRequest> screening = PiiShield.screen(received, policy);
            if (!screening.detections().isEmpty()) {
                metricsPort.recordPiiDetections(screening.detections(), policy.mode());
            }
            if (screening instanceof PiiScreening.Blocked<EmbeddingRequest> blocked) {
                requestAdmission.settle(admission, 0);
                record(received, attribution, admission, new Outcome(null, received.model(), 0, BigDecimal.ZERO, 0, List.of(),
                        "PII_BLOCKED", "pii_detected"), startNanos);
                var builder = ResponseEntity.status(400);
                quotaHeader(builder, admission);
                return builder.body(EmbeddingsErrorDto.of(400, "pii_detected", PiiBlockMessage.of(blocked.detections()), "input"));
            }
            if (screening instanceof PiiScreening.Passed<EmbeddingRequest> passed) {
                request = passed.request();
            }
            request = request.forApiKey(admitted.key().keyId());
        }

        EmbeddingRequest sent = request;
        EmbeddingOutcome outcome = upstream.call(() -> embeddingUseCase.embed(sent), () -> GIVEN_UP_BEFORE_ANY_CALL);
        boolean clientGone = upstream.isGivenUp();
        return switch (outcome) {
            case EmbeddingOutcome.Success success -> {
                requestAdmission.settle(admission, success.response().promptTokens());
                Optional<BigDecimal> priced = costOf(success, request.model());
                BigDecimal cost = priced.orElse(BigDecimal.ZERO);
                boolean unpriced = priced.isEmpty() && success.servedByProvider() != null;
                if (unpriced) {
                    unpricedModels.served(success.servedByProvider(), success.servedModel() != null ? success.servedModel() : request.model());
                }
                record(request, attribution, admission, new Outcome(success.servedByProvider(), success.servedModel(),
                        success.response().promptTokens(), cost, success.upstreamAttempts(), success.failoverChain(),
                        clientGone ? "CANCELLED" : "OK", clientGone ? exchange.cancelledAs() : null), startNanos);
                var builder = ResponseEntity.ok()
                        .header(ATTEMPTS_HEADER, String.valueOf(success.upstreamAttempts()))
                        .header(COST_HEADER, cost.stripTrailingZeros().toPlainString());
                if (success.servedByProvider() != null) {
                    builder.header(PROVIDER_HEADER, success.servedByProvider());
                }
                if (unpriced) {
                    builder.header(UnpricedModels.HEADER, "true");
                }
                if (policyDryRunRule != null) {
                    builder.header("X-Aether-Policy-Dry-Run", policyDryRunRule);
                }
                quotaHeader(builder, admission);
                yield builder.body((Object) EmbeddingsDtoMapper.toDto(success.response(), EmbeddingsDtoMapper.wantsBase64(dto)));
            }
            case EmbeddingOutcome.Failure failure -> {
                requestAdmission.settle(admission, 0);
                ProviderResponse.ProviderError error = failure.error();
                record(request, attribution, admission, new Outcome(null, request.model(), 0, BigDecimal.ZERO, error.upstreamAttempts(),
                        error.failoverChain(), clientGone ? "CANCELLED" : "FAILED", clientGone ? exchange.cancelledAs() : error.errorCode()), startNanos);
                var builder = ResponseEntity.status(error.httpStatus())
                        .header(ATTEMPTS_HEADER, String.valueOf(error.upstreamAttempts()));
                RetryAfterHeader.add(builder, error.retryAfter());
                quotaHeader(builder, admission);
                yield builder.body((Object) EmbeddingsErrorDto.of(error.httpStatus(), error.errorCode(), error.message(), null));
            }
        };
    }

    /** Priced by the upstream model that served the call, by the same rules as a chat completion; only the input price counts. */
    private Optional<BigDecimal> costOf(EmbeddingOutcome.Success success, String alias) {
        return new ServingModel(success.servedByProvider(), success.servedModel())
                .inputOnlyPricing(costModelPort, alias, routingSource == null ? Optional.empty() : routingSource.routeFor(alias))
                .map(pricing -> CostCalculator.costUsd(pricing, success.response().promptTokens(), 0));
    }

    /** Same request_log status vocabulary the chat endpoint writes for its refusals. */
    private static String refusalStatus(Admission.Refused refused) {
        return switch (refused.code()) {
            case "unauthenticated" -> "UNAUTHENTICATED";
            case "ip_rate_limited" -> "IP_RATE_LIMITED";
            case "ip_not_allowed" -> "IP_NOT_ALLOWED";
            case "key_paused_anomaly" -> "KEY_PAUSED_ANOMALY";
            case CustomerBudgetGate.ERROR_CODE -> "CUSTOMER_BUDGET_EXCEEDED";
            default -> "QUOTA_EXCEEDED";
        };
    }

    private ResponseEntity<Object> refusal(Admission.Refused refused) {
        var builder = ResponseEntity.status(refused.status());
        if (refused.status() == 401) {
            builder.header("WWW-Authenticate", "Bearer realm=\"aether-gateway\"");
        }
        if (refused.remainingQuota() != null) {
            builder.header(QUOTA_REMAINING_HEADER, String.valueOf(refused.remainingQuota()));
        }
        return builder.body(EmbeddingsErrorDto.of(refused.status(), refused.code(), refused.detail(), null));
    }

    private static ResponseEntity<Object> error(int status, String code, String message, String param) {
        return ResponseEntity.status(status).body(EmbeddingsErrorDto.of(status, code, message, param));
    }

    private static void quotaHeader(ResponseEntity.BodyBuilder builder, Admission admission) {
        if (admission instanceof Admission.Admitted admitted) {
            builder.header(QUOTA_REMAINING_HEADER, String.valueOf(admitted.allowed().remainingMonthlyTokens()));
        }
    }

    private void record(EmbeddingRequest request, RequestAttribution attribution, Admission admission, Outcome outcome, long startNanos) {
        ApiKeyContext key = switch (admission) {
            case Admission.Admitted admitted -> admitted.key();
            case Admission.GivenUp givenUp -> givenUp.key();
            case Admission.Refused refused -> null;
            case Admission.Unmetered unmetered -> null;
        };
        int totalMs = (int) ((System.nanoTime() - startNanos) / 1_000_000);
        RequestLogEntry entry = new RequestLogEntry(
                UUID.randomUUID(), key != null ? UUID.fromString(key.keyId()) : ANONYMOUS_API_KEY_ID, null,
                request.model(), outcome.provider(), outcome.model(), null, null, false, NO_CACHE, null,
                (int) outcome.inputTokens(), 0, outcome.costUsd(), BigDecimal.ZERO, totalMs, totalMs,
                outcome.attempts(), outcome.failoverChain(), outcome.status(), outcome.errorCode(), Instant.now())
                .withAttribution(attribution.customerId(), attribution.featureId());
        requestLogPort.log(entry);
        if (key != null && spendAnomalyMonitor != null) {
            spendAnomalyMonitor.record(key.keyId(), outcome.costUsd());
        }
        requestAdmission.charge(admission, attribution, outcome.costUsd());
        if (attribution.featureId() != null) {
            metricsPort.recordFeatureRequest(attribution.featureId(), outcome.costUsd().doubleValue());
        }
        auditExport.export(entry, RequestContent.NONE);
        metricsPort.recordRequest(new RequestMetrics(
                outcome.provider(), outcome.model(), request.model(), key != null ? key.keyId() : ANONYMOUS_TAG,
                NO_CACHE, outcome.status(), totalMs, outcome.inputTokens(), 0, outcome.costUsd().doubleValue(), 0));
        genAiTelemetry.record(new GenAiOperation(
                "embeddings", outcome.provider(), request.model(), outcome.provider() != null ? outcome.model() : null,
                outcome.inputTokens(), 0, List.of(), null, null, outcome.costUsd(), NO_CACHE,
                outcome.attempts(), outcome.failoverChain(), outcome.status(), totalMs, null, null));
    }

    private com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor spendAnomalyMonitor;

    /** Issue #116: optional; without it no key is ever paused for a spend spike. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSpendAnomalyMonitor(com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor spendAnomalyMonitor) {
        this.spendAnomalyMonitor = spendAnomalyMonitor;
    }

    /** The connection's address, or the forwarded client address when it came through a trusted proxy (issue #116). */
    private String clientIp(ServerHttpRequest request) {
        return clientIpResolver.resolve(request);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setClientIpResolver(ClientIpResolver clientIpResolver) {
        this.clientIpResolver = clientIpResolver;
    }
}
