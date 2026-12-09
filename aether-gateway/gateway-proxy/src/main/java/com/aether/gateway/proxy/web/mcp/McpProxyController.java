package com.aether.gateway.proxy.web.mcp;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.RequestAttribution;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.SessionId;
import com.aether.gateway.core.domain.mcp.McpAccessPolicy;
import com.aether.gateway.core.domain.mcp.McpCallOutcome;
import com.aether.gateway.core.domain.mcp.McpServer;
import com.aether.gateway.core.domain.mcp.McpToolCall;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.McpAccessPort;
import com.aether.gateway.core.port.McpServerRegistryPort;
import com.aether.gateway.core.port.McpToolCallLogPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.RequestLogPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.InstantSource;
import java.util.Optional;
import java.util.UUID;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;

@RestController
public class McpProxyController {

    private static final Logger log = LoggerFactory.getLogger(McpProxyController.class);
    private static final String SESSION_HEADER = "X-Aether-Session-Id";
    private static final int UNAUTHENTICATED = -32001;
    private static final int HEADER_MISMATCH = -32020;
    private static final int IP_NOT_ALLOWED = -32003;

    private com.aether.gateway.core.port.IpAllowlistStorePort ipAllowlist = com.aether.gateway.core.port.IpAllowlistStorePort.EMPTY;
    private com.aether.gateway.proxy.web.ClientIpResolver clientIpResolver = new com.aether.gateway.proxy.web.ClientIpResolver(java.util.List.of());

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setIpAllowlist(com.aether.gateway.core.port.IpAllowlistStorePort ipAllowlist) {
        this.ipAllowlist = ipAllowlist;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setClientIpResolver(com.aether.gateway.proxy.web.ClientIpResolver clientIpResolver) {
        this.clientIpResolver = clientIpResolver;
    }

    private static final int RATE_LIMITED = -32029;

    private McpProxySettings settings = McpProxySettings.DEFAULTS;
    private com.aether.gateway.core.port.PiiPolicyLookupPort piiPolicies = keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF;
    private com.aether.gateway.core.port.McpToolCallRateLimitPort rateLimiter = new com.aether.gateway.quota.inmemory.InMemoryMcpToolCallRateLimiter();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRateLimiter(com.aether.gateway.core.port.McpToolCallRateLimitPort rateLimiter) {
        this.rateLimiter = rateLimiter;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSettings(McpProxySettings settings) {
        this.settings = settings;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPiiPolicies(com.aether.gateway.core.port.PiiPolicyLookupPort piiPolicies) {
        this.piiPolicies = piiPolicies;
    }

    private record Target(ApiKeyContext key, McpServer server, McpAccessPolicy policy, Optional<SessionId> session,
                          RequestAttribution attribution) {
    }

    private record ToolCall(Target target, String tool, String argumentsSha256, long startNanos) {
    }

    private record Refusal(HttpStatus status, String idJson, int code, String message) {
    }

    private final ApiKeyLookupPort keys;
    private final McpServerRegistryPort registry;
    private final McpAccessPort access;
    private final McpToolCallLogPort callLog;
    private final RequestLogPort requestLog;
    private final MetricsPort metrics;
    private final WebClient webClient;
    private final UnaryOperator<String> environment;
    private final InstantSource clock;
    private final Scheduler virtualThreadScheduler;

    public McpProxyController(ApiKeyLookupPort keys, McpServerRegistryPort registry, McpAccessPort access, McpToolCallLogPort callLog,
                              RequestLogPort requestLogPort, MetricsPort metrics, WebClient webClient, UnaryOperator<String> environment,
                              InstantSource gatewayClock, Scheduler virtualThreadScheduler) {
        this.keys = keys;
        this.registry = registry;
        this.access = access;
        this.callLog = callLog;
        this.requestLog = requestLogPort;
        this.metrics = metrics;
        this.webClient = webClient;
        this.environment = environment;
        this.clock = gatewayClock;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @GetMapping("/mcp/{server}")
    public Mono<Void> get(ServerWebExchange exchange) {
        exchange.getResponse().getHeaders().setAllow(Set.of(HttpMethod.POST, HttpMethod.DELETE));
        return writeError(exchange.getResponse(), new Refusal(HttpStatus.METHOD_NOT_ALLOWED, "null", McpJsonRpc.INVALID_REQUEST,
                "This gateway does not offer a standalone SSE stream; send JSON-RPC messages with POST"));
    }

    @PostMapping("/mcp/{server}")
    public Mono<Void> post(@PathVariable("server") String serverName, ServerWebExchange exchange) {
        ServerHttpResponse response = exchange.getResponse();
        return resolve(serverName, exchange.getRequest())
                .flatMap(target -> target.isRight()
                        ? body(exchange.getRequest()).flatMap(body -> handle(target.right(), body, exchange))
                        : writeError(response, target.left()));
    }

    @DeleteMapping("/mcp/{server}")
    public Mono<Void> delete(@PathVariable("server") String serverName, ServerWebExchange exchange) {
        ServerHttpResponse response = exchange.getResponse();
        return resolve(serverName, exchange.getRequest())
                .flatMap(target -> target.isRight()
                        ? forward(target.right(), HttpMethod.DELETE, new byte[0], exchange.getRequest(), "null",
                        clientResponse -> relay(clientResponse, response, clientResponse.bodyToFlux(DataBuffer.class)))
                        .onErrorResume(UpstreamUnavailable.class, e -> writeError(response, e.refusal()))
                        : writeError(response, target.left()));
    }

    private record Either<L, R>(L left, R right) {
        static <L, R> Either<L, R> left(L value) {
            return new Either<>(value, null);
        }

        static <L, R> Either<L, R> right(R value) {
            return new Either<>(null, value);
        }

        boolean isRight() {
            return right != null;
        }
    }

    private Mono<Either<Refusal, Target>> resolve(String serverName, ServerHttpRequest request) {
        Optional<ApiKeyContext> key = bearer(request).flatMap(keys::findByRawKey);
        if (key.isEmpty()) {
            return Mono.just(Either.left(new Refusal(HttpStatus.UNAUTHORIZED, "null", UNAUTHENTICATED,
                    "A valid API key is required. Send it as 'Authorization: Bearer <key>'.")));
        }
        String clientIp = clientIpResolver.resolve(request);
        if (!ipAllowlist.find(key.get().keyId()).permits(clientIp)) {
            return Mono.just(Either.left(new Refusal(HttpStatus.FORBIDDEN, "null", IP_NOT_ALLOWED,
                    "This API key may not be used from address " + clientIp)));
        }
        Optional<SessionId> session;
        RequestAttribution attribution;
        try {
            session = SessionId.fromHeader(request.getHeaders().getFirst(SESSION_HEADER));
            attribution = RequestAttribution.fromHeaders(
                    request.getHeaders().getFirst(RequestAttribution.CUSTOMER_HEADER),
                    request.getHeaders().getFirst(RequestAttribution.FEATURE_HEADER));
        } catch (IllegalArgumentException e) {
            return Mono.just(Either.left(new Refusal(HttpStatus.BAD_REQUEST, "null", McpJsonRpc.INVALID_REQUEST, e.getMessage())));
        }
        return Mono.fromCallable(() -> target(key.get(), serverName, session, attribution))
                .subscribeOn(virtualThreadScheduler);
    }

    private Either<Refusal, Target> target(
            ApiKeyContext key, String serverName, Optional<SessionId> session, RequestAttribution attribution) {
        McpAccessPolicy policy = access.mcpAccessFor(key.keyId()).orElse(McpAccessPolicy.NONE);
        return registry.find(serverName)
                .filter(server -> policy.allowsServer(server.name()))
                .<Either<Refusal, Target>>map(server -> Either.right(new Target(key, server, policy, session, attribution)))
                .orElseGet(() -> Either.left(new Refusal(HttpStatus.NOT_FOUND, "null", McpJsonRpc.INVALID_REQUEST,
                        "No MCP server named '" + serverName + "' is available to this API key")));
    }

    private Mono<Void> handle(Target target, byte[] body, ServerWebExchange exchange) {
        ServerHttpResponse response = exchange.getResponse();
        return switch (McpJsonRpc.parse(body)) {
            case McpJsonRpc.Invalid invalid ->
                    writeError(response, new Refusal(HttpStatus.BAD_REQUEST, "null", invalid.code(), invalid.message()));
            case McpJsonRpc.Message message -> headerMismatch(message, exchange.getRequest())
                    .map(refusal -> writeError(response, refusal))
                    .orElseGet(() -> dispatch(target, message, body, exchange));
        };
    }

    private Mono<Void> dispatch(Target target, McpJsonRpc.Message message, byte[] body, ServerWebExchange exchange) {
        ServerHttpRequest request = exchange.getRequest();
        ServerHttpResponse response = exchange.getResponse();
        if (McpJsonRpc.TOOLS_CALL.equals(message.method())) {
            return toolCall(target, message, body, exchange);
        }
        Function<ClientResponse, Mono<Void>> relay = McpJsonRpc.TOOLS_LIST.equals(message.method())
                ? clientResponse -> relayFilteredToolsList(target, clientResponse, response)
                : clientResponse -> relay(clientResponse, response, clientResponse.bodyToFlux(DataBuffer.class));
        return forward(target, HttpMethod.POST, body, request, message.idJson(), relay)
                .onErrorResume(UpstreamUnavailable.class, e -> writeError(response, e.refusal()))
                .onErrorResume(ResponseTooLarge.class, e -> writeError(response, tooLarge(message.idJson(), target)));
    }

    private Mono<Void> toolCall(Target target, McpJsonRpc.Message message, byte[] body, ServerWebExchange exchange) {
        ServerHttpResponse response = exchange.getResponse();
        String tool = message.toolName().orElseThrow();
        var call = new ToolCall(target, tool, McpJsonRpc.argumentsSha256(message.arguments()), System.nanoTime());
        if (!target.policy().allowsTool(target.server().name(), tool)) {
            audit(call, McpCallOutcome.DENIED);
            return writeJson(response, HttpStatus.OK, McpJsonRpc.error(message.idJson(), McpJsonRpc.INVALID_PARAMS,
                    "Tool '" + tool + "' is not allowed for this API key"));
        }
        var limit = target.policy().toolCallsPerMinute();
        if (limit.isPresent()) {
            var decision = rateLimiter.tryAcquire(target.key().keyId(), limit.getAsInt(), clock.instant());
            if (!decision.allowed()) {
                audit(call, McpCallOutcome.RATE_LIMITED);
                response.getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, decision.retryAfter().toSeconds())));
                return writeJson(response, HttpStatus.TOO_MANY_REQUESTS, McpJsonRpc.error(message.idJson(), RATE_LIMITED,
                        "This API key may make " + limit.getAsInt() + " MCP tool calls per minute; retry later"));
            }
        }
        if (!settings.piiScreening()) {
            return forwardToolCall(call, message, body, com.aether.gateway.core.domain.pii.PiiPolicy.OFF, exchange);
        }
        return Mono.fromCallable(() -> piiPolicies.policyFor(target.key().keyId()))
                .subscribeOn(virtualThreadScheduler)
                .flatMap(policy -> screenedToolCall(call, message, body, policy, exchange));
    }

    private Mono<Void> screenedToolCall(ToolCall call, McpJsonRpc.Message message, byte[] body,
                                        com.aether.gateway.core.domain.pii.PiiPolicy policy, ServerWebExchange exchange) {
        if (!policy.active()) {
            return forwardToolCall(call, message, body, policy, exchange);
        }
        McpPiiScreen.Screened screened = McpPiiScreen.request(body, policy);
        if (!screened.found()) {
            return forwardToolCall(call, message, body, policy, exchange);
        }
        metrics.recordPiiDetections(screened.detections(), policy.mode());
        if (policy.mode() == com.aether.gateway.core.domain.pii.PiiMode.BLOCK) {
            audit(call, McpCallOutcome.PII_BLOCKED);
            return writeJson(exchange.getResponse(), HttpStatus.OK, McpJsonRpc.error(message.idJson(), McpJsonRpc.INVALID_PARAMS,
                    "Tool arguments contain personal data (" + screened.detections().keySet().stream().map(Enum::name).sorted()
                            .collect(java.util.stream.Collectors.joining(", ")) + ") and this API key blocks it"));
        }
        return forwardToolCall(call, message, screened.body(), policy, exchange);
    }

    private Mono<Void> forwardToolCall(ToolCall call, McpJsonRpc.Message message, byte[] body,
                                       com.aether.gateway.core.domain.pii.PiiPolicy policy, ServerWebExchange exchange) {
        ServerHttpResponse response = exchange.getResponse();
        return forward(call.target(), HttpMethod.POST, body, exchange.getRequest(), message.idJson(),
                clientResponse -> relayToolCall(call, message.idJson(), policy, clientResponse, response))
                .onErrorResume(UpstreamUnavailable.class, e -> {
                    audit(call, McpCallOutcome.UPSTREAM_ERROR);
                    return writeError(response, e.refusal());
                });
    }

    private static final class UpstreamUnavailable extends RuntimeException {
        private final transient Refusal refusal;

        UpstreamUnavailable(Refusal refusal) {
            super(refusal.message(), null, false, false);
            this.refusal = refusal;
        }

        Refusal refusal() {
            return refusal;
        }
    }

    private Mono<Void> forward(Target target, HttpMethod method, byte[] body, ServerHttpRequest request, String idJson,
                               Function<ClientResponse, Mono<Void>> relay) {
        Optional<String> credentialName = target.server().credentialEnvName();
        Optional<String> credential = credentialName.map(environment).filter(value -> !value.isBlank());
        if (credentialName.isPresent() && credential.isEmpty()) {
            return Mono.error(new UpstreamUnavailable(new Refusal(HttpStatus.BAD_GATEWAY, idJson, McpJsonRpc.INTERNAL_ERROR,
                    "The gateway has no credential configured for MCP server '" + target.server().name() + "'")));
        }
        return webClient.method(method)
                .uri(target.server().url())
                .headers(headers -> McpHeaders.forwardRequestHeaders(request.getHeaders(), headers, credential))
                .bodyValue(body)
                .exchangeToMono(relay)
                .onErrorMap(WebClientRequestException.class, e -> {
                    log.warn("MCP server '{}' is unreachable: {}", target.server().name(), e.getMessage());
                    return new UpstreamUnavailable(new Refusal(HttpStatus.BAD_GATEWAY, idJson, McpJsonRpc.INTERNAL_ERROR,
                            "MCP server '" + target.server().name() + "' is unreachable"));
                });
    }

    private Mono<Void> relayFilteredToolsList(Target target, ClientResponse clientResponse, ServerHttpResponse response) {
        boolean sse = isSse(clientResponse);
        return boundedBody(clientResponse)
                .flatMap(bytes -> relay(clientResponse, response, Flux.just(response.bufferFactory().wrap(
                        McpJsonRpc.filterToolsList(bytes, sse, tool -> target.policy().allowsTool(target.server().name(), tool))))));
    }

    private static final class ResponseTooLarge extends RuntimeException {
        ResponseTooLarge() {
            super("response too large", null, false, false);
        }
    }

    private Mono<byte[]> boundedBody(ClientResponse clientResponse) {
        int max = settings.maxResponseBytes();
        return DataBufferUtils.join(clientResponse.bodyToFlux(DataBuffer.class), max)
                .map(buffer -> {
                    byte[] bytes = new byte[buffer.readableByteCount()];
                    buffer.read(bytes);
                    DataBufferUtils.release(buffer);
                    return bytes;
                })
                .defaultIfEmpty(new byte[0])
                .onErrorMap(org.springframework.core.io.buffer.DataBufferLimitException.class, e -> new ResponseTooLarge());
    }

    private Refusal tooLarge(String idJson, Target target) {
        return new Refusal(HttpStatus.BAD_GATEWAY, idJson, McpJsonRpc.INTERNAL_ERROR, "MCP server '" + target.server().name()
                + "' sent a response larger than " + settings.maxResponseBytes() + " bytes");
    }

    private Mono<Void> relayToolCall(ToolCall call, String idJson, com.aether.gateway.core.domain.pii.PiiPolicy policy,
                                     ClientResponse clientResponse, ServerHttpResponse response) {
        boolean sse = isSse(clientResponse);
        return boundedBody(clientResponse)
                .flatMap(bytes -> {
                    McpCallOutcome outcome = clientResponse.statusCode().is2xxSuccessful()
                            ? McpJsonRpc.outcomeOf(bytes, sse)
                            : McpCallOutcome.UPSTREAM_ERROR;
                    if (!policy.active()) {
                        audit(call, outcome);
                        return relay(clientResponse, response, Flux.just(response.bufferFactory().wrap(bytes)));
                    }
                    McpPiiScreen.Screened screened = McpPiiScreen.response(bytes, sse, policy);
                    if (screened.found()) {
                        metrics.recordPiiDetections(screened.detections(), policy.mode());
                    }
                    if (screened.found() && policy.mode() == com.aether.gateway.core.domain.pii.PiiMode.BLOCK) {
                        audit(call, McpCallOutcome.PII_BLOCKED);
                        return writeJson(response, HttpStatus.OK, McpJsonRpc.error(idJson, McpJsonRpc.INTERNAL_ERROR,
                                "The tool result contains personal data and this API key blocks it"));
                    }
                    audit(call, outcome);
                    return relay(clientResponse, response, Flux.just(response.bufferFactory().wrap(screened.body())));
                })
                .onErrorResume(ResponseTooLarge.class, e -> {
                    audit(call, McpCallOutcome.RESPONSE_TOO_LARGE);
                    return writeError(response, tooLarge(idJson, call.target()));
                });
    }

    private static Mono<Void> relay(ClientResponse clientResponse, ServerHttpResponse response, Flux<DataBuffer> body) {
        response.setStatusCode(clientResponse.statusCode());
        McpHeaders.relayResponseHeaders(clientResponse.headers().asHttpHeaders(), response.getHeaders());
        return response.writeWith(body);
    }

    private static boolean isSse(ClientResponse clientResponse) {
        return clientResponse.headers().contentType().filter(MediaType.TEXT_EVENT_STREAM::isCompatibleWith).isPresent();
    }

    private void audit(ToolCall call, McpCallOutcome outcome) {
        Target target = call.target();
        long durationMs = Duration.ofNanos(System.nanoTime() - call.startNanos()).toMillis();
        String sessionId = target.session().map(SessionId::value).orElse(null);
        var record = new McpToolCall(UUID.randomUUID(), target.key().keyId(), target.server().name(), call.tool(),
                call.argumentsSha256(), durationMs, outcome, sessionId, clock.instant());
        metrics.recordMcpToolCall(record.server(), record.tool(), outcome, Duration.ofMillis(durationMs));
        Mono.fromRunnable(() -> persist(record, target.attribution()))
                .subscribeOn(virtualThreadScheduler)
                .subscribe(null, e -> log.warn("Could not record MCP tool call {}: {}", record.id(), e.getMessage()));
    }

    private void persist(McpToolCall call, RequestAttribution attribution) {
        callLog.record(call);
        boolean attributed = attribution.customerId() != null || attribution.featureId() != null;
        if (call.sessionId() != null || attributed) {
            requestLog.log(McpRequestLogEntries.of(call).withAttribution(attribution.customerId(), attribution.featureId()));
        }
        if (attribution.featureId() != null) {
            metrics.recordFeatureRequest(attribution.featureId(), 0);
        }
    }

    private Optional<Refusal> headerMismatch(McpJsonRpc.Message message, ServerHttpRequest request) {
        return McpHeaders.mismatch(request.getHeaders(), message)
                .map(detail -> new Refusal(HttpStatus.BAD_REQUEST, message.idJson(), HEADER_MISMATCH, detail));
    }

    private static Optional<String> bearer(ServerHttpRequest request) {
        return Optional.ofNullable(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION))
                .filter(value -> !value.isBlank())
                .map(value -> value.startsWith("Bearer ") ? value.substring(7) : value);
    }

    private static Mono<byte[]> body(ServerHttpRequest request) {
        return DataBufferUtils.join(request.getBody())
                .map(buffer -> {
                    byte[] bytes = new byte[buffer.readableByteCount()];
                    buffer.read(bytes);
                    DataBufferUtils.release(buffer);
                    return bytes;
                })
                .defaultIfEmpty(new byte[0]);
    }

    private static Mono<Void> writeError(ServerHttpResponse response, Refusal refusal) {
        return writeJson(response, refusal.status(), McpJsonRpc.error(refusal.idJson(), refusal.code(), refusal.message()));
    }

    private static Mono<Void> writeJson(ServerHttpResponse response, HttpStatusCode status, String json) {
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(json.getBytes(StandardCharsets.UTF_8))));
    }
}
