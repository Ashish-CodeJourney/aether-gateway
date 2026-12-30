package com.aether.gateway.proxy.web.batch;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.CostCalculator;
import com.aether.gateway.core.domain.InvalidAttributionException;
import com.aether.gateway.core.domain.RequestAttribution;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.proxy.web.ChatCompletionRequestDto;
import com.aether.gateway.proxy.web.CustomerBudgetGate;
import com.aether.gateway.proxy.web.QuotaHolds;
import com.aether.gateway.proxy.web.WorkToTheEnd;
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
import com.aether.gateway.proxy.web.RequestFields;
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
import java.time.Duration;
import java.time.InstantSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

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

    /** A stored input file, and the parameters its lines set that the provider will not be sent. */
    private record Uploaded(BatchFile file, Set<String> ignored) {
    }

    private record Upload(String alias, ChainMember member, BatchCapability batches, byte[] jsonl, long estimatedTokens, Set<String> ignored) {
    }

    private static final JsonMapper DTO_JSON = JsonMapper.builder()
            .propertyNamingStrategy(tools.jackson.databind.PropertyNamingStrategies.SNAKE_CASE)
            .disable(tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();
    private static final JsonMapper DTO_WRITER = JsonMapper.builder()
            .propertyNamingStrategy(tools.jackson.databind.PropertyNamingStrategies.SNAKE_CASE)
            .changeDefaultPropertyInclusion(inclusion -> inclusion
                    .withValueInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                    .withContentInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL))
            .build();
    private static final int DEFAULT_LIST_LIMIT = 20;
    private static final int MAX_LIST_LIMIT = 100;
    private static final String ERROR_FILE_PREFIX = "file-errors-";

    private final com.aether.gateway.proxy.web.ChatCompletionDtoMapper dtoMapper = new com.aether.gateway.proxy.web.ChatCompletionDtoMapper();
    private com.aether.gateway.core.domain.TokenEstimator tokenEstimator = new com.aether.gateway.core.domain.TokenEstimator(4096);
    private com.aether.gateway.core.port.BreakerStatusUseCase breakerStatus;
    private final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(BatchController.class);

    private final ApiKeyLookupPort keys;
    private final RoutingSource routing;
    private final BatchStorePort store;
    private final CostModelPort costs;
    private final QuotaPort quota;
    private QuotaHolds quotaHolds;
    private final RequestLogPort requestLog;
    private final InstantSource clock;
    private final Scheduler virtualThreadScheduler;
    /** How long a client whose batch could not be stored waits for its provider to cancel it. */
    Duration cancelPatience = Duration.ofSeconds(10);

    public BatchController(ApiKeyLookupPort keys, RoutingSource routing, BatchStorePort store, CostModelPort costs, QuotaPort quota,
                           RequestLogPort requestLogPort, InstantSource gatewayClock, Scheduler virtualThreadScheduler) {
        this.keys = keys;
        this.routing = routing;
        this.store = store;
        this.costs = costs;
        this.quota = quota;
        this.quotaHolds = new QuotaHolds(quota, this::countSettleFailure);
        this.requestLog = requestLogPort;
        this.clock = gatewayClock;
        this.virtualThreadScheduler = virtualThreadScheduler;
    }

    @PostMapping("/v1/files")
    public Mono<ResponseEntity<Object>> uploadFile(ServerWebExchange exchange) {
        return authenticated(exchange.getRequest(), key -> exchange.getMultipartData()
                .flatMap(BatchController::fileContent)
                .flatMap(bytes -> blocking(() -> upload(key, bytes, strict(exchange)))));
    }

    @PostMapping("/v1/batches")
    public Mono<ResponseEntity<Object>> createBatch(@RequestBody(required = false) Map<String, Object> body, ServerWebExchange exchange) {
        Map<String, Object> request = body == null ? Map.of() : body;
        return authenticated(exchange.getRequest(), key -> settling(() -> create(key, request, attributionOf(exchange.getRequest()))));
    }

    @GetMapping("/v1/batches")
    public Mono<ResponseEntity<Object>> listBatches(
            @org.springframework.web.bind.annotation.RequestParam(value = "limit", required = false) Integer limit,
            @org.springframework.web.bind.annotation.RequestParam(value = "after", required = false) String after,
            ServerWebExchange exchange) {
        return authenticated(exchange.getRequest(), key -> blocking(() -> ResponseEntity.ok(list(key.keyId(), limit, after))));
    }

    @GetMapping("/v1/batches/{id}")
    public Mono<ResponseEntity<Object>> retrieveBatch(@PathVariable("id") String id, ServerWebExchange exchange) {
        return authenticated(exchange.getRequest(), key -> settling(() -> refresh(key, id, BatchCapability::retrieve)));
    }

    @PostMapping("/v1/batches/{id}/cancel")
    public Mono<ResponseEntity<Object>> cancelBatch(@PathVariable("id") String id, ServerWebExchange exchange) {
        return authenticated(exchange.getRequest(), key -> settling(() -> refresh(key, id, BatchCapability::cancel)));
    }

    @GetMapping("/v1/files/{id}/content")
    public Mono<ResponseEntity<Object>> fileContent(@PathVariable("id") String id, ServerWebExchange exchange) {
        return authenticated(exchange.getRequest(), key -> settling(() -> download(key, id)));
    }

    private static boolean strict(ServerWebExchange exchange) {
        try {
            return RequestFields.strict(exchange.getRequest().getHeaders().getFirst(RequestFields.STRICT_HEADER));
        } catch (IllegalArgumentException e) {
            throw badRequest(e.getMessage());
        }
    }

    private ResponseEntity<Object> upload(ApiKeyContext key, byte[] content, boolean strict) {
        Uploaded uploaded = uploadInput(key, content, strict);
        return okReporting(uploaded.ignored(), fileObject(uploaded.file(), content.length));
    }

    private static ResponseEntity<Object> okReporting(Set<String> ignored, Object body) {
        var response = ResponseEntity.ok();
        String header = RequestFields.header(List.of(), ignored);
        return header == null ? response.body(body) : response.header(RequestFields.IGNORED_HEADER, header).body(body);
    }

    private Uploaded uploadInput(ApiKeyContext key, byte[] content, boolean strict) {
        Upload upload = prepare(content, key.keyId(), strict);
        boolean providerStores = upload.batches().storesInput();
        String providerFileId = providerStores ? upload.batches().uploadInput(upload.jsonl()) : "";
        var file = new BatchFile(newId("file-"), key.keyId(), upload.member().provider(), providerFileId, BatchFilePurpose.INPUT,
                upload.alias(), upload.member().model(), clock.instant(), upload.estimatedTokens());
        store.saveFile(file);
        if (!providerStores) {
            store.saveInputContent(file.id(), upload.jsonl());
        }
        return new Uploaded(file, upload.ignored());
    }

    /**
     * Issue #26: one pass of the background poller. Refreshes up to
     * {@code limit} batches that are not yet settled, oldest first, and
     * settles those that have ended. Returns how many it settled.
     */
    public int pollUnsettled(int limit) {
        return store.unsettledJobs(limit).stream()
                .mapToInt(job -> {
                    try {
                        return settle(refreshJob(job, BatchCapability::retrieve)) ? 1 : 0;
                    } catch (RuntimeException e) {
                        log.warn("Batch {} could not be refreshed: {}", job.id(), e.getMessage());
                        return 0;
                    }
                })
                .sum();
    }

    private Map<String, Object> list(String keyId, Integer requestedLimit, String after) {
        int limit = Math.clamp(requestedLimit == null ? DEFAULT_LIST_LIMIT : requestedLimit, 1, MAX_LIST_LIMIT);
        List<BatchJob> jobs = store.jobsForKey(keyId, 10_000);
        List<BatchJob> page = jobs.stream()
                .dropWhile(job -> after != null && !job.id().equals(after))
                .skip(after == null ? 0 : 1)
                .limit(limit + 1L)
                .toList();
        List<BatchJob> data = page.stream().limit(limit).toList();
        Map<String, Object> object = new LinkedHashMap<>();
        object.put("object", "list");
        object.put("data", data.stream().map(BatchController::batchObject).toList());
        object.put("first_id", data.isEmpty() ? null : data.getFirst().id());
        object.put("last_id", data.isEmpty() ? null : data.getLast().id());
        object.put("has_more", page.size() > limit);
        return object;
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
        settleQuietly("customer_budget", () -> customerBudgets.release(probe));
    }

    private ResponseEntity<Object> create(ApiKeyContext key, Map<String, Object> request, RequestAttribution attribution) {
        String inputFileId = String.valueOf(request.getOrDefault("input_file_id", ""));
        String endpoint = String.valueOf(request.getOrDefault("endpoint", DEFAULT_ENDPOINT));
        String window = String.valueOf(request.getOrDefault("completion_window", DEFAULT_COMPLETION_WINDOW));
        return ResponseEntity.ok(batchObject(createJob(key, inputFileId, endpoint, window, attribution)));
    }

    private BatchJob createJob(ApiKeyContext key, String inputFileId, String endpoint, String window, RequestAttribution attribution) {
        BatchFile input = ownedFile(key, inputFileId)
                .filter(file -> file.purpose() == BatchFilePurpose.INPUT)
                .orElseThrow(() -> notFound("No batch input file '" + inputFileId + "'"));
        requireCustomerWithinBudget(key, attribution);
        BatchCapability batches = capability(input.provider(), key.keyId());
        var submission = batches.storesInput()
                ? com.aether.gateway.core.domain.batch.BatchSubmission.ofFile(input.providerFileId())
                : com.aether.gateway.core.domain.batch.BatchSubmission.ofRequests(requestsOf(input));
        String batchId = newId("batch_");
        long reserved = reserve(key, batchId, input.estimatedTokens());
        Runnable refund = () -> settleQuietly("tokens", () -> quota.reconcile(key.keyId(), settlementRequestId(batchId), -reserved));
        ProviderBatch created;
        try {
            created = batches.create(submission, endpoint, window);
        } catch (RuntimeException e) {
            refund.run();
            throw e;
        }
        var job = new BatchJob(batchId, key.keyId(), input.provider(), created.id(), input.routeAlias(), input.model(),
                endpoint, input.id(), null, created.status(), created.counts(), clock.instant(), attribution)
                .withReservedTokens(reserved);
        try {
            store.saveJob(job);
        } catch (RuntimeException e) {
            log.error("Provider {} accepted batch {}, but it could not be stored and will not be settled", job.provider(), created.id(), e);
            if (cancelledUnused(batches, job)) {
                refund.run();
            }
            throw e;
        }
        if (metrics != null) {
            metrics.recordBatchCreated(job.provider());
        }
        return job;
    }

    /**
     * Whether the provider agreed in time to give up the batch, and
     * reported no finished line when it did. If not it may bill for it, and
     * the key stays charged. Some providers count finished lines only once
     * the batch has ended, so it may still bill for a few.
     */
    private boolean cancelledUnused(BatchCapability batches, BatchJob job) {
        try {
            ProviderBatch cancelled = CompletableFuture.supplyAsync(() -> batches.cancel(job.providerBatchId()), Thread::startVirtualThread)
                    .orTimeout(cancelPatience.toMillis(), TimeUnit.MILLISECONDS).join();
            return Set.of("cancelling", "cancelled").contains(cancelled.status()) && cancelled.counts().completed() == 0;
        } catch (RuntimeException e) {
            log.warn("Batch {} could not be cancelled at provider {}; its estimate stays charged", job.providerBatchId(), job.provider(), e);
            return false;
        }
    }

    /** A store that fails to take something back does not change what the client is answered. */
    private void settleQuietly(String what, Runnable settlement) {
        try {
            settlement.run();
        } catch (RuntimeException e) {
            log.warn("Could not give back the {} reserved for a batch", what, e);
            countSettleFailure(what);
        }
    }

    private void countSettleFailure(String what) {
        if (metrics != null) {
            metrics.recordQuotaSettleFailure(what);
        }
    }

    /** The gateway's one register of reservations, which a shutdown gives back. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setQuotaHolds(QuotaHolds quotaHolds) {
        this.quotaHolds = quotaHolds;
    }

    @PostMapping("/v1/messages/batches")
    public Mono<ResponseEntity<Object>> createMessageBatch(@RequestBody(required = false) Map<String, Object> body,
                                                           ServerWebExchange exchange) {
        Map<String, Object> request = body == null ? Map.of() : body;
        return authenticated(exchange.getRequest(),
                key -> settling(() -> createMessageBatch(key, request, attributionOf(exchange.getRequest()), strict(exchange))));
    }

    @GetMapping("/v1/messages/batches")
    public Mono<ResponseEntity<Object>> listMessageBatches(
            @org.springframework.web.bind.annotation.RequestParam(value = "limit", required = false) Integer limit,
            @org.springframework.web.bind.annotation.RequestParam(value = "after_id", required = false) String after,
            ServerWebExchange exchange) {
        return authenticated(exchange.getRequest(), key -> blocking(() -> {
            Map<String, Object> page = list(key.keyId(), limit, after);
            Map<String, Object> object = new LinkedHashMap<>();
            object.put("data", store.jobsForKey(key.keyId(), 10_000).stream()
                    .filter(job -> ((List<?>) page.get("data")).stream()
                            .anyMatch(item -> job.id().equals(((Map<?, ?>) item).get("id"))))
                    .map(BatchController::messageBatchObject)
                    .toList());
            object.put("has_more", page.get("has_more"));
            object.put("first_id", page.get("first_id"));
            object.put("last_id", page.get("last_id"));
            return ResponseEntity.ok(object);
        }));
    }

    @GetMapping("/v1/messages/batches/{id}")
    public Mono<ResponseEntity<Object>> retrieveMessageBatch(@PathVariable("id") String id, ServerWebExchange exchange) {
        return authenticated(exchange.getRequest(), key -> settling(() -> ResponseEntity.ok(
                messageBatchObject(refreshOwned(key, id, BatchCapability::retrieve)))));
    }

    @PostMapping("/v1/messages/batches/{id}/cancel")
    public Mono<ResponseEntity<Object>> cancelMessageBatch(@PathVariable("id") String id, ServerWebExchange exchange) {
        return authenticated(exchange.getRequest(), key -> settling(() -> ResponseEntity.ok(
                messageBatchObject(refreshOwned(key, id, BatchCapability::cancel)))));
    }

    @GetMapping("/v1/messages/batches/{id}/results")
    public Mono<ResponseEntity<Object>> messageBatchResults(@PathVariable("id") String id, ServerWebExchange exchange) {
        return authenticated(exchange.getRequest(), key -> settling(() -> anthropicResults(key, id)));
    }

    /**
     * Issue #26: Anthropic's Message Batches API in front of the same
     * pipeline. Each request's params are translated to an OpenAI chat
     * completion line, so the batch is routed, reserved, settled and
     * billed exactly like one uploaded through {@code /v1/files}.
     */
    private ResponseEntity<Object> createMessageBatch(
            ApiKeyContext key, Map<String, Object> request, RequestAttribution attribution, boolean strict) {
        JsonNode requests = JSON.valueToTree(request).path("requests");
        if (!requests.isArray() || requests.isEmpty()) {
            throw badRequest("A message batch needs a non-empty 'requests' array");
        }
        StringBuilder jsonl = new StringBuilder();
        Set<String> ignored = new TreeSet<>();
        for (JsonNode entry : requests) {
            JsonNode params = entry.path("params");
            if (!params.isObject()) {
                throw badRequest("Every message batch request needs a custom_id and a params object");
            }
            ObjectNode line = JSON.createObjectNode();
            line.put("custom_id", entry.path("custom_id").asString(""));
            line.put("method", "POST");
            line.put("url", DEFAULT_ENDPOINT);
            var translated = anthropicParams(params);
            List<String> refused = RequestFields.refused(translated);
            if (!refused.isEmpty()) {
                throw new Refusal(HttpStatus.BAD_REQUEST, RequestFields.UNSUPPORTED,
                        RequestFields.refusal(refused, translated.model(), List.of()));
            }
            ignored.addAll(RequestFields.ignored(translated));
            line.set("body", DTO_WRITER.valueToTree(translated.withOtherFields(Map.of())));
            jsonl.append(JSON.writeValueAsString(line)).append('\n');
        }
        refuseWhenStrict(strict, ignored);
        Uploaded input = uploadInput(key, jsonl.toString().getBytes(StandardCharsets.UTF_8), strict);
        ignored.addAll(input.ignored());
        return okReporting(ignored, messageBatchObject(
                createJob(key, input.file().id(), DEFAULT_ENDPOINT, DEFAULT_COMPLETION_WINDOW, attribution)));
    }

    private static com.aether.gateway.proxy.web.ChatCompletionRequestDto anthropicParams(JsonNode params) {
        try {
            return com.aether.gateway.proxy.web.anthropic.AnthropicRequestTranslation.toChatRequest(params);
        } catch (RuntimeException e) {
            throw badRequest("A message batch request's params are not a valid Messages request: " + e.getMessage());
        }
    }

    private BatchJob refreshOwned(ApiKeyContext key, String id, ProviderCall call) {
        BatchJob job = store.findJob(id)
                .filter(found -> found.apiKeyId().equals(key.keyId()))
                .orElseThrow(() -> notFound("No batch '" + id + "'"));
        BatchJob updated = refreshJob(job, call);
        settle(updated);
        return updated;
    }

    private ResponseEntity<Object> anthropicResults(ApiKeyContext key, String id) {
        BatchJob job = store.findJob(id)
                .filter(found -> found.apiKeyId().equals(key.keyId()))
                .orElseThrow(() -> notFound("No batch '" + id + "'"));
        BatchFile output = Optional.ofNullable(job.outputFileId()).flatMap(store::findFile)
                .orElseThrow(() -> notFound("Batch '" + id + "' has no results yet"));
        settle(job);
        BatchResults results = capability(output.provider(), output.apiKeyId()).results(output.providerFileId());
        String openAi = results.translated() ? openAiOutput(results) : new String(results.jsonl(), StandardCharsets.UTF_8);
        String anthropic = openAi.lines()
                .filter(line -> !line.isBlank())
                .map(line -> JSON.writeValueAsString(anthropicResultLine(JSON.readTree(line))))
                .reduce(new StringBuilder(), (text, line) -> text.append(line).append('\n'), StringBuilder::append)
                .toString();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/x-jsonl")).body(anthropic);
    }

    private ObjectNode anthropicResultLine(JsonNode openAiLine) {
        ObjectNode line = JSON.createObjectNode();
        line.put("custom_id", openAiLine.path("custom_id").asString(""));
        ObjectNode result = line.putObject("result");
        JsonNode response = openAiLine.path("response");
        if (response.isObject() && response.path("status_code").asInt(0) == 200 && response.path("body").isObject()) {
            ObjectNode body = ((ObjectNode) response.get("body")).deepCopy();
            if (!body.path("created").isNumber()) {
                body.put("created", 0L);
            }
            if (!body.path("id").isString()) {
                body.put("id", response.path("request_id").asString(openAiLine.path("custom_id").asString("")));
            }
            var completion = dtoMapper.responseFromJson(JSON.writeValueAsString(body));
            result.put("type", "succeeded");
            result.set("message", DTO_WRITER.valueToTree(
                    com.aether.gateway.proxy.web.anthropic.AnthropicResponseTranslation.toMessage(completion)));
            return line;
        }
        JsonNode error = openAiLine.path("error");
        String message = error.path("message").asString(response.path("body").path("error").path("message").asString(""));
        result.put("type", "errored");
        ObjectNode envelope = result.putObject("error");
        envelope.put("type", "error");
        ObjectNode detail = envelope.putObject("error");
        detail.put("type", error.path("code").asString("api_error"));
        detail.put("message", message);
        return line;
    }

    private static Map<String, Object> messageBatchObject(BatchJob job) {
        boolean ended = job.isFinished();
        var counts = job.counts();
        Map<String, Object> requestCounts = new LinkedHashMap<>();
        requestCounts.put("processing", ended ? 0 : Math.max(0, counts.total() - counts.completed() - counts.failed()));
        requestCounts.put("succeeded", counts.completed());
        requestCounts.put("errored", "cancelled".equals(job.status()) || "expired".equals(job.status()) ? 0 : counts.failed());
        requestCounts.put("canceled", "cancelled".equals(job.status()) ? Math.max(0, counts.total() - counts.completed()) : 0);
        requestCounts.put("expired", "expired".equals(job.status()) ? Math.max(0, counts.total() - counts.completed()) : 0);
        Map<String, Object> object = new LinkedHashMap<>();
        object.put("id", job.id());
        object.put("type", "message_batch");
        object.put("processing_status", ended ? "ended" : "cancelling".equals(job.status()) ? "canceling" : "in_progress");
        object.put("request_counts", requestCounts);
        object.put("ended_at", null);
        object.put("created_at", job.createdAt().toString());
        object.put("expires_at", job.createdAt().plus(java.time.Duration.ofHours(24)).toString());
        object.put("archived_at", null);
        object.put("cancel_initiated_at", null);
        object.put("results_url", job.outputFileId() == null ? null : "/v1/messages/batches/" + job.id() + "/results");
        return object;
    }

    /**
     * Issue #26: reserves the batch's estimated tokens against the key's
     * monthly budget, refusing the batch when they do not fit. The
     * reservation is committed at once, since a batch outlives a
     * request's reservation, and settled against real usage when the
     * batch ends.
     */
    private long reserve(ApiKeyContext key, String batchId, long estimatedTokens) {
        QuotaHolds.Hold hold = quotaHolds.open();
        if (hold.reserve(key, "batch:" + batchId, estimatedTokens, QuotaHolds.CustomerCharge.NONE) instanceof QuotaHolds.Outcome.Rejected refused) {
            throw new Refusal(HttpStatus.TOO_MANY_REQUESTS, refused.rejected().reason(),
                    "The batch's estimated " + estimatedTokens + " tokens exceed what is left of this key's budget ("
                            + refused.rejected().remainingMonthlyTokens() + " tokens)");
        }
        hold.settle(estimatedTokens);
        return estimatedTokens;
    }

    private List<com.aether.gateway.core.domain.batch.BatchRequest> requestsOf(BatchFile input) {
        byte[] content = store.inputContent(input.id())
                .orElseThrow(() -> new Refusal(HttpStatus.BAD_GATEWAY, "The input of batch file '" + input.id() + "' is no longer held"));
        return new String(content, StandardCharsets.UTF_8).lines()
                .filter(line -> !line.isBlank())
                .map(BatchController::parseLine)
                .map(line -> new com.aether.gateway.core.domain.batch.BatchRequest(line.path("custom_id").asString(""), toDomain(line)))
                .toList();
    }

    private com.aether.gateway.core.domain.ChatCompletionRequest toDomain(JsonNode line) {
        try {
            return dtoMapper.toDomain(body(line));
        } catch (RuntimeException e) {
            throw badRequest("A batch line's body is not a valid chat completion request: " + e.getMessage());
        }
    }

    private static ChatCompletionRequestDto body(JsonNode line) {
        return DTO_JSON.treeToValue(line.get("body"), ChatCompletionRequestDto.class);
    }

    private interface ProviderCall {
        ProviderBatch apply(BatchCapability batches, String providerBatchId);
    }

    private ResponseEntity<Object> refresh(ApiKeyContext key, String id, ProviderCall call) {
        BatchJob job = store.findJob(id)
                .filter(found -> found.apiKeyId().equals(key.keyId()))
                .orElseThrow(() -> notFound("No batch '" + id + "'"));
        BatchJob updated = refreshJob(job, call);
        settle(updated);
        return ResponseEntity.ok(batchObject(updated));
    }

    private BatchJob refreshJob(BatchJob job, ProviderCall call) {
        ProviderBatch latest = call.apply(capability(job.provider(), job.apiKeyId()), job.providerBatchId());
        String outputFileId = Optional.ofNullable(job.outputFileId())
                .or(() -> Optional.ofNullable(latest.outputFileId())
                        .map(providerFileId -> registerOutput(job, outputFileIdFor(job.id()), providerFileId)))
                .orElse(null);
        String errorFileId = Optional.ofNullable(job.errorFileId())
                .or(() -> Optional.ofNullable(latest.errorFileId())
                        .map(providerFileId -> registerOutput(job, ERROR_FILE_PREFIX + job.id(), providerFileId)))
                .orElse(null);
        BatchJob updated = job.withProgress(latest.status(), latest.counts(), outputFileId, errorFileId);
        store.saveJob(updated);
        return updated;
    }

    private String registerOutput(BatchJob job, String fileId, String providerFileId) {
        var output = new BatchFile(fileId, job.apiKeyId(), job.provider(), providerFileId, BatchFilePurpose.OUTPUT,
                job.routeAlias(), job.model(), clock.instant());
        store.saveFile(output);
        return output.id();
    }

    /**
     * Issue #26: once a batch has ended, settles its reservation against
     * real usage: a batch with results is billed at batch prices, one
     * without gives its reservation back. Each batch settles once, and a
     * results file billed before settlement existed is not billed again.
     */
    private boolean settle(BatchJob job) {
        if (!job.isFinished()) {
            return false;
        }
        Optional<BatchFile> output = Optional.ofNullable(job.outputFileId()).flatMap(store::findFile);
        Optional<BatchResults> results = output.map(file -> capability(file.provider(), file.apiKeyId()).results(file.providerFileId()));
        if (!store.claimSettlement(job.id())) {
            return false;
        }
        if (output.isPresent() && !store.claimUsage(output.get().id())) {
            return true;
        }
        long actual = results.map(found -> found.inputTokens() + found.outputTokens()).orElse(0L);
        quota.reconcile(job.apiKeyId(), settlementRequestId(job.id()), actual - job.reservedTokens());
        BigDecimal cost = results.map(found -> bill(output.get(), job, found)).orElse(null);
        store.recordUsage(job.id(), new com.aether.gateway.core.domain.batch.BatchUsage(
                results.map(BatchResults::inputTokens).orElse(0L), results.map(BatchResults::outputTokens).orElse(0L), cost));
        if (metrics != null) {
            metrics.recordBatchSettled(job.provider(), job.status(),
                    results.map(BatchResults::inputTokens).orElse(0L), results.map(BatchResults::outputTokens).orElse(0L),
                    cost == null ? 0 : cost.doubleValue());
        }
        return true;
    }

    private static String settlementRequestId(String batchId) {
        return "batch-settle:" + batchId;
    }

    private ResponseEntity<Object> download(ApiKeyContext key, String id) {
        BatchFile file = ownedFile(key, id)
                .filter(found -> found.purpose() == BatchFilePurpose.OUTPUT)
                .orElseThrow(() -> notFound("No batch output file '" + id + "'"));
        store.findJob(batchIdOf(file.id())).ifPresent(this::settle);
        BatchResults results = capability(file.provider(), file.apiKeyId()).results(file.providerFileId());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/jsonl"))
                .body(results.translated() ? openAiOutput(results) : new String(results.jsonl(), StandardCharsets.UTF_8));
    }

    /** Issue #26: writes per-line outcomes from a provider without OpenAI's batch format as OpenAI batch output JSONL. */
    private String openAiOutput(BatchResults results) {
        StringBuilder out = new StringBuilder();
        for (int index = 0; index < results.outcomes().size(); index++) {
            var outcome = results.outcomes().get(index);
            ObjectNode line = JSON.createObjectNode();
            line.put("id", "batch_req_" + index);
            line.put("custom_id", outcome.customId());
            if (outcome.succeeded()) {
                ObjectNode response = line.putObject("response");
                response.put("status_code", outcome.status());
                response.put("request_id", outcome.response().id());
                response.set("body", JSON.readTree(dtoMapper.toJson(dtoMapper.toDto(outcome.response()))));
                line.putNull("error");
            } else {
                line.putNull("response");
                ObjectNode error = line.putObject("error");
                error.put("code", outcome.code());
                error.put("message", outcome.message());
            }
            out.append(JSON.writeValueAsString(line)).append('\n');
        }
        return out.toString();
    }

    private BigDecimal bill(BatchFile file, BatchJob job, BatchResults results) {
        BigDecimal cost = costs.pricingFor(file.provider(), file.model())
                .map(pricing -> CostCalculator.batchCostUsd(pricing, results.inputTokens(), results.outputTokens()))
                .orElse(null);
        RequestAttribution attribution = job.attribution();
        if (cost != null) {
            customerBudgets.charge(file.apiKeyId(), attribution, cost);
        }
        if (metrics != null && attribution.featureId() != null) {
            metrics.recordFeatureRequest(attribution.featureId(), cost == null ? 0 : cost.doubleValue());
        }
        requestLog.log(new RequestLogEntry(
                UUID.randomUUID(), UUID.fromString(file.apiKeyId()), job.id(), file.routeAlias(), file.provider(),
                file.model(), null, null, false, NO_CACHE, null, saturated(results.inputTokens()), saturated(results.outputTokens()),
                cost, null, null, 0, 1, List.of(file.provider()), "OK", null, clock.instant())
                .withAttribution(attribution.customerId(), attribution.featureId()));
        if (spendAnomalyMonitor != null) {
            spendAnomalyMonitor.record(file.apiKeyId(), cost);
        }
        return cost;
    }

    private com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor spendAnomalyMonitor;

    /** Issue #116: optional; without it no key is ever paused for a spend spike. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSpendAnomalyMonitor(com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor spendAnomalyMonitor) {
        this.spendAnomalyMonitor = spendAnomalyMonitor;
    }

    private static void refuseWhenStrict(boolean strict, Set<String> ignored) {
        if (strict && !ignored.isEmpty()) {
            throw new Refusal(HttpStatus.BAD_REQUEST, RequestFields.UNSUPPORTED, RequestFields.strictRefusal(ignored));
        }
    }

    /**
     * What the lines of a batch lose on their way into a provider's own
     * format. A provider that reads the file itself gets every field as
     * it was sent, and answers for it line by line, so there is nothing
     * to report for one.
     */
    private Set<String> ignoredBy(ChainMember member, BatchCapability batches, List<JsonNode> lines, boolean strict) {
        if (batches.storesInput()) {
            return Set.of();
        }
        Set<String> fields = new TreeSet<>();
        Set<String> parameters = new TreeSet<>();
        for (JsonNode line : lines) {
            ChatCompletionRequestDto body = body(line);
            List<String> refused = RequestFields.refused(body);
            if (!refused.isEmpty()) {
                throw new Refusal(HttpStatus.BAD_REQUEST, RequestFields.UNSUPPORTED,
                        RequestFields.refusal(refused, member.model(), List.of(member.provider())));
            }
            fields.addAll(RequestFields.ignored(body));
            var request = toDomain(line);
            routing.adapterFor(member.provider())
                    .map(adapter -> adapter.ignoredParameters(request.withOptions(request.options().withStrict(strict))))
                    .map(RequestParameter::wireNames)
                    .ifPresent(parameters::addAll);
        }
        refuseWhenStrict(strict, fields);
        if (strict && !parameters.isEmpty()) {
            throw new Refusal(HttpStatus.BAD_REQUEST, RequestFields.UNSUPPORTED, RequestFields.strictRefusal(parameters, member.provider()));
        }
        fields.addAll(parameters);
        return fields;
    }

    private Upload prepare(byte[] content, String keyId, boolean strict) {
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
                .filter(candidate -> !breakerOpen(candidate))
                .findFirst()
                .orElseThrow(() -> badRequest("No healthy provider in route '" + alias + "' offers a batch API"));
        String rewritten = lines.stream()
                .map(line -> {
                    ((ObjectNode) line.get("body")).put("model", member.model());
                    return JSON.writeValueAsString(line);
                })
                .reduce(new StringBuilder(), (text, line) -> text.append(line).append('\n'), StringBuilder::append)
                .toString();
        long estimate = lines.stream().mapToLong(line -> tokenEstimator.estimatePessimisticTotal(toDomain(line))).sum();
        BatchCapability batches = capability(member.provider(), keyId);
        Set<String> ignored = ignoredBy(member, batches, lines, strict);
        return new Upload(alias, member, batches, rewritten.getBytes(StandardCharsets.UTF_8), estimate, ignored);
    }

    private boolean breakerOpen(ChainMember member) {
        return breakerStatus != null && breakerStatus.allStatuses().stream()
                .anyMatch(status -> status.provider().equals(member.provider()) && status.model().equals(member.model())
                        && status.state() == com.aether.gateway.core.domain.BreakerState.OPEN)
                || breakerStatus != null && breakerStatus.statusFor(member.provider())
                .filter(status -> status.model().equals(member.model()))
                .filter(status -> status.state() == com.aether.gateway.core.domain.BreakerState.OPEN)
                .isPresent();
    }

    /** Issue #26: estimates each line's tokens for the budget reservation; the gateway's own estimator when wired. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTokenEstimator(com.aether.gateway.core.domain.TokenEstimator tokenEstimator) {
        this.tokenEstimator = tokenEstimator;
    }

    /** Issue #26: optional; without it a batch may be pinned to a provider whose breaker is open. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBreakerStatus(com.aether.gateway.core.port.BreakerStatusUseCase breakerStatus) {
        this.breakerStatus = breakerStatus;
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

    /** Work that reserves or settles a key's quota. It is finished also when the client goes away, so that no batch is charged in part. */
    private Mono<ResponseEntity<Object>> settling(Supplier<ResponseEntity<Object>> work) {
        return WorkToTheEnd.run(virtualThreadScheduler, work);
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
        object.put("error_file_id", job.errorFileId());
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
        return outputFileId.startsWith(ERROR_FILE_PREFIX)
                ? outputFileId.substring(ERROR_FILE_PREFIX.length())
                : outputFileId.substring("file-".length());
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
                .or(() -> Optional.ofNullable(request.getHeaders().getFirst("x-api-key")).map(String::trim))
                .filter(value -> !value.isBlank());
    }
}
