package com.aether.gateway.proxy.web.batch;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.CostCalculator;
import com.aether.gateway.core.domain.InvalidAttributionException;
import com.aether.gateway.core.domain.RequestAttribution;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.proxy.web.CustomerBudgetGate;
import com.aether.gateway.core.domain.batch.BatchFile;
import com.aether.gateway.core.domain.batch.BatchFilePurpose;
import com.aether.gateway.core.domain.batch.BatchJob;
import com.aether.gateway.core.domain.batch.BatchProviderException;
import com.aether.gateway.core.domain.batch.BatchResults;
import com.aether.gateway.core.domain.batch.ProviderBatch;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.BatchStorePort;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.proxy.web.ErrorEnvelopeDto;
import com.aether.gateway.router.routing.RoutingSource;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.http.codec.multipart.FormFieldPart;
import org.springframework.http.codec.multipart.Part;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.InstantSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;

/**
 * Issue #26: OpenAI-compatible batch API ({@code /v1/files} and
 * {@code /v1/batches}). Every file and batch gets a gateway id owned by
 * the API key that made it; another key sees it as missing. A batch is
 * pinned to the first provider in its route's chain that has a batch
 * API, and its usage is billed, at batch prices, the first time its
 * results are downloaded.
 */
@RestController
public class BatchController {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String DEFAULT_ENDPOINT = "/v1/chat/completions";
    private static final String DEFAULT_COMPLETION_WINDOW = "24h";
    private static final String NO_CACHE = "BYPASS";

    private static final class Refusal extends RuntimeException {
        private final HttpStatus status;
        private final String code;

        Refusal(HttpStatus status, String detail) {
            this(status, status.name().toLowerCase(java.util.Locale.ROOT), detail);
        }

        Refusal(HttpStatus status, String code, String detail) {
            super(detail, null, false, false);
            this.status = status;
            this.code = code;
        }
    }

    private record Upload(String alias, ChainMember member, BatchCapability batches, byte[] jsonl) {
    }

    private final ApiKeyLookupPort keys;
    private final RoutingSource routing;
    private final BatchStorePort store;
    private final CostModelPort costs;
    private final QuotaPort quota;
    private final RequestLogPort requestLog;
    private final InstantSource clock;
    private final Scheduler virtualThreadScheduler;

    public BatchController(ApiKeyLookupPort keys, RoutingSource routing, BatchStorePort store, CostModelPort costs, QuotaPort quota,
                           RequestLogPort requestLogPort, InstantSource gatewayClock, Scheduler virtualThreadScheduler) {
        this.keys = keys;
        this.routing = routing;
        this.store = store;
        this.costs = costs;
        this.quota = quota;
        this.requestLog = requestLogPort;
        this.clock = gatewayClock;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @PostMapping("/v1/files")
    public Mono<ResponseEntity<Object>> uploadFile(ServerWebExchange exchange) {
        return authenticated(exchange.getRequest(), key -> exchange.getMultipartData()
                .flatMap(BatchController::fileContent)
                .flatMap(bytes -> blocking(() -> upload(key, bytes))));
    }

    @PostMapping("/v1/batches")
    public Mono<ResponseEntity<Object>> createBatch(@RequestBody(required = false) Map<String, Object> body, ServerWebExchange exchange) {
        Map<String, Object> request = body == null ? Map.of() : body;
        return authenticated(exchange.getRequest(), key -> blocking(() -> create(key, request, attributionOf(exchange.getRequest()))));
    }

    @GetMapping("/v1/batches/{id}")
    public Mono<ResponseEntity<Object>> retrieveBatch(@PathVariable("id") String id, ServerWebExchange exchange) {
        return authenticated(exchange.getRequest(), key -> blocking(() -> refresh(key, id, BatchCapability::retrieve)));
    }

    @PostMapping("/v1/batches/{id}/cancel")
    public Mono<ResponseEntity<Object>> cancelBatch(@PathVariable("id") String id, ServerWebExchange exchange) {
        return authenticated(exchange.getRequest(), key -> blocking(() -> refresh(key, id, BatchCapability::cancel)));
    }

    @GetMapping("/v1/files/{id}/content")
    public Mono<ResponseEntity<Object>> fileContent(@PathVariable("id") String id, ServerWebExchange exchange) {
        return authenticated(exchange.getRequest(), key -> blocking(() -> download(key, id)));
    }

    private ResponseEntity<Object> upload(ApiKeyContext key, byte[] content) {
        Upload upload = prepare(content, key.keyId());
        String providerFileId = upload.batches().uploadInput(upload.jsonl());
        var file = new BatchFile(newId("file-"), key.keyId(), upload.member().provider(), providerFileId, BatchFilePurpose.INPUT,
                upload.alias(), upload.member().model(), clock.instant());
        store.saveFile(file);
        return ResponseEntity.ok(fileObject(file, upload.jsonl().length));
    }

    private static RequestAttribution attributionOf(ServerHttpRequest request) {
        try {
            return RequestAttribution.fromHeaders(
                    request.getHeaders().getFirst(RequestAttribution.CUSTOMER_HEADER),
                    request.getHeaders().getFirst(RequestAttribution.FEATURE_HEADER));
        } catch (InvalidAttributionException e) {
            throw new Refusal(HttpStatus.BAD_REQUEST, InvalidAttributionException.ERROR_CODE, e.getMessage());
        }
    }

    /**
     * Issue #109: a batch's cost is only known once its results are billed, so
     * creation is refused only while the customer is already at its budget.
     */
    private void requireCustomerWithinBudget(ApiKeyContext key, RequestAttribution attribution) {
        String probe = "batch-admission:" + UUID.randomUUID();
        if (!customerBudgets.admit(key.keyId(), attribution, probe, BigDecimal.ZERO)) {
            throw new Refusal(HttpStatus.TOO_MANY_REQUESTS, CustomerBudgetGate.ERROR_CODE, customerBudgets.exceededMessage(attribution));
        }
        customerBudgets.release(probe);
    }

    private ResponseEntity<Object> create(ApiKeyContext key, Map<String, Object> request, RequestAttribution attribution) {
        String inputFileId = String.valueOf(request.getOrDefault("input_file_id", ""));
        String endpoint = String.valueOf(request.getOrDefault("endpoint", DEFAULT_ENDPOINT));
        String window = String.valueOf(request.getOrDefault("completion_window", DEFAULT_COMPLETION_WINDOW));
        BatchFile input = ownedFile(key, inputFileId)
                .filter(file -> file.purpose() == BatchFilePurpose.INPUT)
                .orElseThrow(() -> notFound("No batch input file '" + inputFileId + "'"));
        requireCustomerWithinBudget(key, attribution);
        ProviderBatch created = capability(input.provider(), key.keyId()).create(com.aether.gateway.core.domain.batch.BatchSubmission.ofFile(input.providerFileId()), endpoint, window);
        var job = new BatchJob(newId("batch_"), key.keyId(), input.provider(), created.id(), input.routeAlias(), input.model(),
                endpoint, input.id(), null, created.status(), created.counts(), clock.instant(), attribution);
        store.saveJob(job);
        return ResponseEntity.ok(batchObject(job));
    }

    private interface ProviderCall {
        ProviderBatch apply(BatchCapability batches, String providerBatchId);
    }

    private ResponseEntity<Object> refresh(ApiKeyContext key, String id, ProviderCall call) {
        BatchJob job = store.findJob(id)
                .filter(found -> found.apiKeyId().equals(key.keyId()))
                .orElseThrow(() -> notFound("No batch '" + id + "'"));
        ProviderBatch latest = call.apply(capability(job.provider(), job.apiKeyId()), job.providerBatchId());
        String outputFileId = Optional.ofNullable(job.outputFileId())
                .or(() -> Optional.ofNullable(latest.outputFileId()).map(providerFileId -> registerOutput(job, providerFileId)))
                .orElse(null);
        BatchJob updated = job.withProgress(latest.status(), latest.counts(), outputFileId);
        store.saveJob(updated);
        return ResponseEntity.ok(batchObject(updated));
    }

    private String registerOutput(BatchJob job, String providerFileId) {
        var output = new BatchFile(outputFileIdFor(job.id()), job.apiKeyId(), job.provider(), providerFileId, BatchFilePurpose.OUTPUT,
                job.routeAlias(), job.model(), clock.instant());
        store.saveFile(output);
        return output.id();
    }

    private ResponseEntity<Object> download(ApiKeyContext key, String id) {
        BatchFile file = ownedFile(key, id)
                .filter(found -> found.purpose() == BatchFilePurpose.OUTPUT)
                .orElseThrow(() -> notFound("No batch output file '" + id + "'"));
        BatchResults results = capability(file.provider(), file.apiKeyId()).results(file.providerFileId());
        if (store.claimUsage(file.id())) {
            bill(file, results);
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/jsonl"))
                .body(new String(results.jsonl(), StandardCharsets.UTF_8));
    }

    private void bill(BatchFile file, BatchResults results) {
        BigDecimal cost = costs.pricingFor(file.provider(), file.model())
                .map(pricing -> CostCalculator.batchCostUsd(pricing, results.inputTokens(), results.outputTokens()))
                .orElse(null);
        quota.reconcile(file.apiKeyId(), "batch:" + file.id(), results.inputTokens() + results.outputTokens());
        RequestAttribution attribution = store.findJob(batchIdOf(file.id())).map(BatchJob::attribution).orElse(RequestAttribution.NONE);
        if (cost != null) {
            customerBudgets.charge(file.apiKeyId(), attribution, cost);
        }
        if (metrics != null && attribution.featureId() != null) {
            metrics.recordFeatureRequest(attribution.featureId(), cost == null ? 0 : cost.doubleValue());
        }
        requestLog.log(new RequestLogEntry(
                UUID.randomUUID(), UUID.fromString(file.apiKeyId()), batchIdOf(file.id()), file.routeAlias(), file.provider(),
                file.model(), null, null, false, NO_CACHE, null, saturated(results.inputTokens()), saturated(results.outputTokens()),
                cost, null, null, 0, 1, List.of(file.provider()), "OK", null, clock.instant())
                .withAttribution(attribution.customerId(), attribution.featureId()));
        if (spendAnomalyMonitor != null) {
            spendAnomalyMonitor.record(file.apiKeyId(), cost);
        }
    }

    private com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor spendAnomalyMonitor;

    /** Issue #116: optional; without it no key is ever paused for a spend spike. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSpendAnomalyMonitor(com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor spendAnomalyMonitor) {
        this.spendAnomalyMonitor = spendAnomalyMonitor;
    }

    private Upload prepare(byte[] content, String keyId) {
        List<JsonNode> lines = new String(content, StandardCharsets.UTF_8).lines()
                .filter(line -> !line.isBlank())
                .map(BatchController::parseLine)
                .toList();
        List<String> aliases = lines.stream().map(line -> line.path("body").path("model").asString("")).distinct().toList();
        if (lines.isEmpty() || aliases.size() != 1 || aliases.getFirst().isBlank()) {
            throw badRequest("Every line of a batch must have a body.model, and all lines must name the same model");
        }
        String alias = aliases.getFirst();
        List<ChainMember> chain = routing.routeFor(alias)
                .orElseThrow(() -> badRequest("No route named '" + alias + "'"))
                .chain();
        ChainMember member = chain.stream()
                .filter(candidate -> routing.adapterFor(candidate.provider()).flatMap(adapter -> adapter.batches()).isPresent())
                .findFirst()
                .orElseThrow(() -> badRequest("No provider in route '" + alias + "' offers a batch API"));
        String rewritten = lines.stream()
                .map(line -> {
                    ((ObjectNode) line.get("body")).put("model", member.model());
                    return JSON.writeValueAsString(line);
                })
                .reduce(new StringBuilder(), (text, line) -> text.append(line).append('\n'), StringBuilder::append)
                .toString();
        return new Upload(alias, member, capability(member.provider(), keyId), rewritten.getBytes(StandardCharsets.UTF_8));
    }

    private static JsonNode parseLine(String line) {
        try {
            JsonNode node = JSON.readTree(line);
            if (node.isObject() && node.path("body").isObject()) {
                return node;
            }
        } catch (JacksonException e) {
            throw badRequest("A batch line is not valid JSON: " + e.getOriginalMessage());
        }
        throw badRequest("Every batch line must be a JSON object with a body object");
    }

    private BatchCapability capability(String provider, String keyId) {
        try {
            return routing.adapterFor(provider)
                    .flatMap(adapter -> adapter.batches(keyId))
                    .orElseThrow(() -> new Refusal(HttpStatus.BAD_GATEWAY, "Provider '" + provider + "' no longer offers a batch API"));
        } catch (com.aether.gateway.router.credentials.ProviderCredentialUnavailableException e) {
            throw badRequest(e.getMessage() + "; the batch is not submitted with any other credential");
        }
    }

    private Optional<BatchFile> ownedFile(ApiKeyContext key, String id) {
        return store.findFile(id).filter(file -> file.apiKeyId().equals(key.keyId()));
    }

    private com.aether.gateway.core.port.CustomerBudgetStorePort customerBudgetStore = com.aether.gateway.core.port.CustomerBudgetStorePort.EMPTY;
    private com.aether.gateway.core.port.CustomerSpendPort customerSpend = com.aether.gateway.core.port.CustomerSpendPort.UNLIMITED;
    private CustomerBudgetGate customerBudgets = CustomerBudgetGate.NONE;
    private com.aether.gateway.core.port.MetricsPort metrics;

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
    public void setMetrics(com.aether.gateway.core.port.MetricsPort metrics) {
        this.metrics = metrics;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setIpAllowlist(com.aether.gateway.core.port.IpAllowlistStorePort ipAllowlist) {
        this.ipAllowlist = ipAllowlist;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setClientIpResolver(com.aether.gateway.proxy.web.ClientIpResolver clientIpResolver) {
        this.clientIpResolver = clientIpResolver;
    }

    private com.aether.gateway.core.port.IpAllowlistStorePort ipAllowlist = com.aether.gateway.core.port.IpAllowlistStorePort.EMPTY;
    private com.aether.gateway.proxy.web.ClientIpResolver clientIpResolver = new com.aether.gateway.proxy.web.ClientIpResolver(List.of());

    private Mono<ResponseEntity<Object>> authenticated(ServerHttpRequest request,
                                                       java.util.function.Function<ApiKeyContext, Mono<ResponseEntity<Object>>> handler) {
        Optional<ApiKeyContext> key = bearer(request).flatMap(keys::findByRawKey);
        String clientIp = clientIpResolver.resolve(request);
        if (key.isPresent() && !ipAllowlist.find(key.get().keyId()).permits(clientIp)) {
            return Mono.just(error(HttpStatus.FORBIDDEN, "ip_not_allowed", "This API key may not be used from address " + clientIp));
        }
        return key
                .map(handler)
                .orElseGet(() -> Mono.just(error(HttpStatus.UNAUTHORIZED,
                        "A valid API key is required. Send it as 'Authorization: Bearer <key>'.")))
                .onErrorResume(Refusal.class, e -> Mono.just(error(e.status, e.code, e.getMessage())))
                .onErrorResume(BatchProviderException.class, e -> Mono.just(error(providerStatus(e), e.getMessage())));
    }

    private Mono<ResponseEntity<Object>> blocking(Callable<ResponseEntity<Object>> work) {
        return Mono.fromCallable(work).subscribeOn(virtualThreadScheduler);
    }

    private static Mono<byte[]> fileContent(MultiValueMap<String, Part> parts) {
        boolean batchPurpose = parts.getOrDefault("purpose", List.of()).stream()
                .anyMatch(part -> part instanceof FormFieldPart field && "batch".equals(field.value()));
        if (!batchPurpose) {
            return Mono.error(badRequest("Only purpose 'batch' files are accepted"));
        }
        return Optional.ofNullable(parts.getFirst("file"))
                .filter(FilePart.class::isInstance)
                .map(part -> DataBufferUtils.join(part.content()).map(buffer -> {
                    byte[] bytes = new byte[buffer.readableByteCount()];
                    buffer.read(bytes);
                    DataBufferUtils.release(buffer);
                    return bytes;
                }).defaultIfEmpty(new byte[0]))
                .orElseGet(() -> Mono.error(badRequest("A 'file' part is required")));
    }

    private static Map<String, Object> fileObject(BatchFile file, long bytes) {
        Map<String, Object> object = new LinkedHashMap<>();
        object.put("id", file.id());
        object.put("object", "file");
        object.put("bytes", bytes);
        object.put("created_at", file.createdAt().getEpochSecond());
        object.put("filename", "batch-input.jsonl");
        object.put("purpose", "batch");
        return object;
    }

    private static Map<String, Object> batchObject(BatchJob job) {
        Map<String, Object> object = new LinkedHashMap<>();
        object.put("id", job.id());
        object.put("object", "batch");
        object.put("endpoint", job.endpoint());
        object.put("errors", null);
        object.put("input_file_id", job.inputFileId());
        object.put("completion_window", DEFAULT_COMPLETION_WINDOW);
        object.put("status", job.status());
        object.put("output_file_id", job.outputFileId());
        object.put("error_file_id", null);
        object.put("created_at", job.createdAt().getEpochSecond());
        object.put("request_counts", Map.of(
                "total", job.counts().total(), "completed", job.counts().completed(), "failed", job.counts().failed()));
        object.put("metadata", Map.of("aether_route", job.routeAlias(), "aether_provider", job.provider()));
        return object;
    }

    private static String outputFileIdFor(String batchId) {
        return "file-" + batchId;
    }

    private static String batchIdOf(String outputFileId) {
        return outputFileId.substring("file-".length());
    }

    private static String newId(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "");
    }

    private static Integer saturated(long tokens) {
        return (int) Math.min(Integer.MAX_VALUE, tokens);
    }

    private static HttpStatus providerStatus(BatchProviderException e) {
        HttpStatus status = HttpStatus.resolve(e.status());
        return status == null ? HttpStatus.BAD_GATEWAY : status;
    }

    private static Refusal badRequest(String detail) {
        return new Refusal(HttpStatus.BAD_REQUEST, detail);
    }

    private static Refusal notFound(String detail) {
        return new Refusal(HttpStatus.NOT_FOUND, detail);
    }

    private static ResponseEntity<Object> error(HttpStatus status, String detail) {
        return error(status, status.name().toLowerCase(java.util.Locale.ROOT), detail);
    }

    private static ResponseEntity<Object> error(HttpStatus status, String code, String detail) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(new ErrorEnvelopeDto("https://aether.dev/problems/" + code, code, status.value(), detail, null));
    }

    private static Optional<String> bearer(ServerHttpRequest request) {
        return Optional.ofNullable(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION))
                .filter(value -> value.startsWith("Bearer "))
                .map(value -> value.substring(7).trim())
                .filter(value -> !value.isBlank());
    }
}
