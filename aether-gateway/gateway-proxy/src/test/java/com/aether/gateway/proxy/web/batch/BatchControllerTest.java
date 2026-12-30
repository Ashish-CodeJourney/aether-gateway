package com.aether.gateway.proxy.web.batch;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.BreakerState;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderBreakerStatus;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.batch.BatchCounts;
import com.aether.gateway.core.domain.batch.BatchOutcome;
import com.aether.gateway.core.domain.batch.BatchRequest;
import com.aether.gateway.core.domain.batch.BatchSubmission;
import com.aether.gateway.core.port.BreakerStatusUseCase;
import com.aether.gateway.core.domain.batch.BatchProviderException;
import com.aether.gateway.core.domain.batch.BatchResults;
import com.aether.gateway.core.domain.batch.ProviderBatch;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.observability.inmemory.InMemoryBatchStore;
import com.aether.gateway.router.routing.RoutingSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.BodyInserters;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;

class BatchControllerTest {

    private static final String RAW_KEY = "ak_live_owner";
    private static final String OTHER_RAW_KEY = "ak_live_other";
    private static final String KEY_ID = "11111111-1111-1111-1111-111111111111";
    private static final String OTHER_KEY_ID = "22222222-2222-2222-2222-222222222222";
    private static final String SMALL_RAW_KEY = "ak_live_small";
    private static final String SMALL_KEY_ID = "33333333-3333-3333-3333-333333333333";
    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");

    private static final String INPUT = """
            {"custom_id":"a","method":"POST","url":"/v1/chat/completions","body":{"model":"gpt","messages":[{"role":"user","content":"hi"}]}}
            {"custom_id":"b","method":"POST","url":"/v1/chat/completions","body":{"model":"gpt","messages":[{"role":"user","content":"yo"}]}}
            """;

    private static final String OUTPUT = """
            {"id":"r1","custom_id":"a","response":{"status_code":200,"body":{"usage":{"prompt_tokens":600000,"completion_tokens":200000}}}}
            {"id":"r2","custom_id":"b","response":{"status_code":200,"body":{"usage":{"prompt_tokens":400000,"completion_tokens":300000}}}}
            """;

    /** A provider batch API held in memory: every batch completes as soon as it is retrieved. */
    private static final class StubBatches implements BatchCapability {
        private final Map<String, String> uploads = new ConcurrentHashMap<>();
        private final List<String> cancelled = new CopyOnWriteArrayList<>();
        private int results;
        private volatile String finalStatus = "completed";
        private volatile String errorFile;
        private volatile String output = OUTPUT;
        private volatile Runnable beforeCreating = () -> { };
        private volatile Runnable beforeCancelling = () -> { };
        private volatile String statusWhenCancelled = "cancelling";
        private volatile int doneWhenCancelled;

        @Override
        public String uploadInput(byte[] jsonl) {
            String id = "file-up-" + uploads.size();
            uploads.put(id, new String(jsonl, StandardCharsets.UTF_8));
            return id;
        }

        @Override
        public ProviderBatch create(BatchSubmission submission, String endpoint, String completionWindow) {
            beforeCreating.run();
            String providerInputFileId = submission.providerInputFileId();
            if (!uploads.containsKey(providerInputFileId)) {
                throw new BatchProviderException(400, "unknown file");
            }
            return new ProviderBatch("batch-up-1", "validating", null, new BatchCounts(2, 0, 0));
        }

        @Override
        public ProviderBatch retrieve(String providerBatchId) {
            return "completed".equals(finalStatus)
                    ? new ProviderBatch(providerBatchId, "completed", "file-up-out", new BatchCounts(2, 2, 0), errorFile)
                    : new ProviderBatch(providerBatchId, finalStatus, null, new BatchCounts(2, 0, 2));
        }

        @Override
        public ProviderBatch cancel(String providerBatchId) {
            beforeCancelling.run();
            cancelled.add(providerBatchId);
            return new ProviderBatch(providerBatchId, statusWhenCancelled, null, new BatchCounts(2, doneWhenCancelled, 0));
        }

        @Override
        public synchronized BatchResults results(String providerOutputFileId) {
            results++;
            return new BatchResults(output.getBytes(StandardCharsets.UTF_8), 1_000_000, 500_000);
        }
    }

    private static final class StubAdapter implements ProviderAdapter {
        private final String name;
        private final Optional<BatchCapability> batches;

        StubAdapter(String name, Optional<BatchCapability> batches) {
            this.name = name;
            this.batches = batches;
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public java.util.Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
            var ignored = java.util.EnumSet.copyOf(java.util.Set.of(RequestParameter.SEED, RequestParameter.FREQUENCY_PENALTY));
            ignored.retainAll(RequestParameter.askedForBy(request));
            if (request.options().strict() && request.temperature() != null && request.temperature() > 1) {
                ignored.add(RequestParameter.TEMPERATURE);
            }
            return ignored;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<BatchCapability> batches() {
            return batches;
        }

        @Override
        public Optional<BatchCapability> batches(String apiKeyId) {
            if (OTHER_KEY_ID.equals(apiKeyId) && "openai".equals(name)) {
                throw new com.aether.gateway.router.credentials.ProviderCredentialUnavailableException(name, "team-b-openai");
            }
            return batches;
        }
    }

    private record Reconciled(String keyId, String requestId, long tokens) {
    }

    private record Reserved(String keyId, String requestId, long tokens) {
    }

    private record Fixture(WebTestClient client, StubBatches batches, List<RequestLogEntry> requestLog, List<Reconciled> quota,
                           List<Reserved> reserved, BatchController controller, NativeBatches nativeBatches) {
    }

    /** A provider with no file API: it takes domain requests at creation and answers per-line outcomes. */
    private static final class NativeBatches implements BatchCapability {
        private final List<BatchRequest> received = new CopyOnWriteArrayList<>();
        private volatile String status = "in_progress";

        @Override
        public boolean storesInput() {
            return false;
        }

        @Override
        public ProviderBatch create(BatchSubmission submission, String endpoint, String completionWindow) {
            received.addAll(submission.requests());
            return new ProviderBatch("msgbatch_1", "in_progress", null, new BatchCounts(submission.requests().size(), 0, 0));
        }

        @Override
        public ProviderBatch retrieve(String providerBatchId) {
            return "completed".equals(status)
                    ? new ProviderBatch(providerBatchId, "completed", providerBatchId, new BatchCounts(2, 1, 1))
                    : new ProviderBatch(providerBatchId, status, null, new BatchCounts(2, 0, 0));
        }

        @Override
        public ProviderBatch cancel(String providerBatchId) {
            return new ProviderBatch(providerBatchId, "cancelling", null, new BatchCounts(2, 0, 0));
        }

        @Override
        public BatchResults results(String providerOutputFileId) {
            var response = new ChatCompletionResponse("msg_1", "chat.completion", NOW.getEpochSecond(), "claude-haiku",
                    List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hello"), "stop")), Usage.of(10, 5));
            return BatchResults.of(List.of(
                    BatchOutcome.succeeded("a", response),
                    BatchOutcome.failed("b", 400, "invalid_request", "too long")));
        }
    }

    private static final ThreadLocal<InMemoryBatchStore> STORE = ThreadLocal.withInitial(InMemoryBatchStore::new);

    @org.junit.jupiter.api.BeforeEach
    void freshStore() {
        STORE.set(new InMemoryBatchStore());
        SCHEDULER.set(Schedulers.immediate());
    }

    private static final ThreadLocal<reactor.core.scheduler.Scheduler> SCHEDULER = ThreadLocal.withInitial(Schedulers::immediate);

    /** Each reading is a second after the last, so batches created in turn have distinct, ordered creation times. */
    private static InstantSource ticking() {
        var ticks = new java.util.concurrent.atomic.AtomicLong();
        return () -> NOW.plusSeconds(ticks.getAndIncrement());
    }

    private static Fixture fixture() {
        return fixture(com.aether.gateway.core.port.IpAllowlistStorePort.EMPTY);
    }

    private static Fixture fixture(com.aether.gateway.core.port.IpAllowlistStorePort ipAllowlist) {
        return fixture(ipAllowlist, com.aether.gateway.core.port.CustomerBudgetStorePort.EMPTY,
                com.aether.gateway.core.port.CustomerSpendPort.UNLIMITED);
    }

    private static Fixture fixture(com.aether.gateway.core.port.IpAllowlistStorePort ipAllowlist,
                                   com.aether.gateway.core.port.CustomerBudgetStorePort budgets,
                                   com.aether.gateway.core.port.CustomerSpendPort spend) {
        var batches = new StubBatches();
        var nativeBatches = new NativeBatches();
        Map<String, ProviderAdapter> adapters = Map.of(
                "no-batches", new StubAdapter("no-batches", Optional.empty()),
                "openai", new StubAdapter("openai", Optional.of(batches)),
                "broken", new StubAdapter("broken", Optional.of(batches)),
                "anthropic", new StubAdapter("anthropic", Optional.of(nativeBatches)));
        Map<String, RouteConfig> routes = Map.of(
                "gpt", new RouteConfig("gpt", List.of(new ChainMember("no-batches", "local-model", null),
                        new ChainMember("openai", "gpt-4o-mini", null))),
                "guarded", new RouteConfig("guarded", List.of(new ChainMember("broken", "broken-model", null),
                        new ChainMember("openai", "gpt-4o-mini", null))),
                "claude", new RouteConfig("claude", List.of(new ChainMember("anthropic", "claude-haiku", null))),
                "local", new RouteConfig("local", List.of(new ChainMember("no-batches", "local-model", null))));
        RoutingSource routing = new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return Optional.ofNullable(routes.get(alias));
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                return Optional.ofNullable(adapters.get(providerName));
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return routes;
            }
        };
        List<RequestLogEntry> requestLog = new CopyOnWriteArrayList<>();
        List<Reconciled> quota = new CopyOnWriteArrayList<>();
        List<Reserved> reserved = new CopyOnWriteArrayList<>();
        QuotaPort quotaPort = new QuotaPort() {
            @Override
            public QuotaDecision checkAndReserve(ApiKeyContext key, String requestId, long estimatedTokens) {
                if (key.monthlyTokenBudget() != null && estimatedTokens > key.monthlyTokenBudget()) {
                    return new QuotaDecision.Rejected("budget_exceeded", key.monthlyTokenBudget());
                }
                reserved.add(new Reserved(key.keyId(), requestId, estimatedTokens));
                return new QuotaDecision.Allowed(requestId, 0, false);
            }

            @Override
            public void reconcile(String keyId, String requestId, long actualTokens) {
                quota.add(new Reconciled(keyId, requestId, actualTokens));
            }

            @Override
            public void releaseConcurrencySlot(String keyId, String requestId) {
            }
        };
        Map<String, ApiKeyContext> keys = Map.of(
                RAW_KEY, new ApiKeyContext(KEY_ID, null, null, null),
                OTHER_RAW_KEY, new ApiKeyContext(OTHER_KEY_ID, null, null, null),
                SMALL_RAW_KEY, new ApiKeyContext(SMALL_KEY_ID, null, null, 150L));
        var pricing = new ModelPricing("openai", "gpt-4o-mini", new BigDecimal("1.00"), new BigDecimal("2.00"));
        var controller = new BatchController(
                raw -> Optional.ofNullable(keys.get(raw)), routing, STORE.get(),
                (provider, model) -> Optional.of(pricing).filter(p -> p.provider().equals(provider) && p.model().equals(model)),
                quotaPort, requestLog::add, ticking(), SCHEDULER.get());
        controller.setIpAllowlist(ipAllowlist);
        controller.setCustomerBudgetStore(budgets);
        controller.setCustomerSpend(spend);
        controller.setTokenEstimator(new TokenEstimator(100));
        controller.setBreakerStatus(new BreakerStatusUseCase() {
            @Override
            public List<ProviderBreakerStatus> allStatuses() {
                return List.of();
            }

            @Override
            public Optional<ProviderBreakerStatus> statusFor(String provider) {
                return "broken".equals(provider)
                        ? Optional.of(new ProviderBreakerStatus("broken", "broken-model", BreakerState.OPEN))
                        : Optional.empty();
            }
        });
        return new Fixture(WebTestClient.bindToController(controller).build(), batches, requestLog, quota, reserved, controller,
                nativeBatches);
    }

    private static WebTestClient.ResponseSpec upload(Fixture fixture, String rawKey, String jsonl) {
        var parts = new MultipartBodyBuilder();
        parts.part("purpose", "batch");
        parts.part("file", jsonl.getBytes(StandardCharsets.UTF_8)).filename("input.jsonl");
        return fixture.client().post().uri("/v1/files")
                .header("Authorization", "Bearer " + rawKey)
                .body(BodyInserters.fromMultipartData(parts.build()))
                .exchange();
    }

    private static String uploadedFileId(Fixture fixture) {
        return upload(fixture, RAW_KEY, INPUT).expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody().get("id").toString();
    }

    private static WebTestClient.ResponseSpec createBatch(Fixture fixture, String rawKey, String inputFileId) {
        return fixture.client().post().uri("/v1/batches")
                .header("Authorization", "Bearer " + rawKey)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("input_file_id", inputFileId, "endpoint", "/v1/chat/completions", "completion_window", "24h"))
                .exchange();
    }

    private static String createdBatchId(Fixture fixture) {
        return createBatch(fixture, RAW_KEY, uploadedFileId(fixture)).expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody().get("id").toString();
    }

    private static WebTestClient.ResponseSpec get(Fixture fixture, String rawKey, String uri) {
        return fixture.client().get().uri(uri).header("Authorization", "Bearer " + rawKey).exchange();
    }

    private static String outputFileId(Fixture fixture, String batchId) {
        return get(fixture, RAW_KEY, "/v1/batches/" + batchId).expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody().get("output_file_id").toString();
    }

    @Test
    void aKeyUsedFromOutsideItsIpAllowlistIsRefusedWith403() {
        var allowlists = new com.aether.gateway.quota.inmemory.InMemoryIpAllowlistStore();
        allowlists.save(KEY_ID, com.aether.gateway.core.domain.IpAllowlist.of(List.of("10.0.0.0/8")));
        var fixture = fixture(allowlists);

        get(fixture, RAW_KEY, "/v1/batches/batch_x").expectStatus().isForbidden()
                .expectBody().jsonPath("$.title").isEqualTo("ip_not_allowed");
    }

    @Test
    void everyBatchEndpointNeedsAnApiKey() {
        var fixture = fixture();

        fixture.client().post().uri("/v1/batches").contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
                .expectStatus().isUnauthorized();
        fixture.client().get().uri("/v1/batches/batch_x").header("Authorization", "Bearer wrong").exchange()
                .expectStatus().isUnauthorized();
        fixture.client().get().uri("/v1/files/file-x/content").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void anUploadIsSentToTheFirstProviderInTheRouteWithABatchApiWithTheAliasReplacedByItsModel() {
        var fixture = fixture();

        upload(fixture, RAW_KEY, INPUT).expectStatus().isOk()
                .expectBody()
                .jsonPath("$.object").isEqualTo("file")
                .jsonPath("$.purpose").isEqualTo("batch")
                .jsonPath("$.id").value(id -> assertThat(id.toString()).startsWith("file-").isNotEqualTo("file-up-0"));

        String sent = fixture.batches().uploads.get("file-up-0");
        assertThat(sent).contains("\"model\":\"gpt-4o-mini\"").doesNotContain("\"model\":\"gpt\"");
        assertThat(sent.lines()).hasSize(2);
    }

    @Test
    void anUploadIsRefusedWhenItsLinesNameDifferentRoutesOrNoProviderHasABatchApi() {
        var fixture = fixture();
        String mixed = INPUT.replaceFirst("\"model\":\"gpt\"", "\"model\":\"local\"");

        upload(fixture, RAW_KEY, mixed).expectStatus().isBadRequest();
        upload(fixture, RAW_KEY, INPUT.replace("\"gpt\"", "\"local\"")).expectStatus().isBadRequest()
                .expectBody().jsonPath("$.detail").value(detail -> assertThat(detail.toString()).contains("batch"));
        upload(fixture, RAW_KEY, INPUT.replace("\"gpt\"", "\"nope\"")).expectStatus().isBadRequest();
        upload(fixture, RAW_KEY, "not json\n").expectStatus().isBadRequest();

        assertThat(fixture.batches().uploads).isEmpty();
    }

    @Test
    void aBatchIsCreatedFromAnUploadedFileAndAnsweredInOpenAiShapeWithGatewayIds() {
        var fixture = fixture();
        String fileId = uploadedFileId(fixture);

        createBatch(fixture, RAW_KEY, fileId).expectStatus().isOk()
                .expectBody()
                .jsonPath("$.object").isEqualTo("batch")
                .jsonPath("$.id").value(id -> assertThat(id.toString()).startsWith("batch_").isNotEqualTo("batch-up-1"))
                .jsonPath("$.input_file_id").isEqualTo(fileId)
                .jsonPath("$.endpoint").isEqualTo("/v1/chat/completions")
                .jsonPath("$.status").isEqualTo("validating")
                .jsonPath("$.request_counts.total").isEqualTo(2);
    }

    @Test
    void anotherKeysFilesAndBatchesLookLikeTheyDoNotExist() {
        var fixture = fixture();
        String fileId = uploadedFileId(fixture);
        String batchId = createdBatchId(fixture);

        createBatch(fixture, OTHER_RAW_KEY, fileId).expectStatus().isNotFound();
        get(fixture, OTHER_RAW_KEY, "/v1/batches/" + batchId).expectStatus().isNotFound();
        fixture.client().post().uri("/v1/batches/" + batchId + "/cancel").header("Authorization", "Bearer " + OTHER_RAW_KEY)
                .exchange().expectStatus().isNotFound();
        get(fixture, RAW_KEY, "/v1/batches/batch_missing").expectStatus().isNotFound();
        assertThat(fixture.batches().cancelled).isEmpty();
    }

    @Test
    void retrievingACompletedBatchReportsItsOutputFileUnderAGatewayId() {
        var fixture = fixture();
        String batchId = createdBatchId(fixture);

        get(fixture, RAW_KEY, "/v1/batches/" + batchId).expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("completed")
                .jsonPath("$.request_counts.completed").isEqualTo(2)
                .jsonPath("$.output_file_id").value(id -> assertThat(id.toString()).startsWith("file-").isNotEqualTo("file-up-out"));
        assertThat(outputFileId(fixture, batchId)).isEqualTo(outputFileId(fixture, batchId));
    }

    @Test
    void aBatchCanBeCancelled() {
        var fixture = fixture();
        String batchId = createdBatchId(fixture);

        fixture.client().post().uri("/v1/batches/" + batchId + "/cancel").header("Authorization", "Bearer " + RAW_KEY)
                .exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("cancelling");
        assertThat(fixture.batches().cancelled).containsExactly("batch-up-1");
    }

    @Test
    void downloadingResultsReturnsTheOutputAndBillsTheKeyOnceAtBatchPrices() {
        var fixture = fixture();
        String batchId = createdBatchId(fixture);
        String outputFileId = outputFileId(fixture, batchId);

        get(fixture, RAW_KEY, "/v1/files/" + outputFileId + "/content").expectStatus().isOk()
                .expectBody(String.class).isEqualTo(OUTPUT);
        get(fixture, RAW_KEY, "/v1/files/" + outputFileId + "/content").expectStatus().isOk();

        assertThat(fixture.requestLog()).singleElement().satisfies(entry -> {
            assertThat(entry.apiKeyId()).hasToString(KEY_ID);
            assertThat(entry.routeAlias()).isEqualTo("gpt");
            assertThat(entry.provider()).isEqualTo("openai");
            assertThat(entry.model()).isEqualTo("gpt-4o-mini");
            assertThat(entry.traceId()).isEqualTo(batchId);
            assertThat(entry.inputTokens()).isEqualTo(1_000_000);
            assertThat(entry.outputTokens()).isEqualTo(500_000);
            assertThat(entry.costUsd()).isEqualByComparingTo(new BigDecimal("1.00"));
            assertThat(entry.status()).isEqualTo("OK");
            assertThat(entry.cacheOutcome()).isEqualTo("BYPASS");
        });
        assertThat(fixture.reserved()).containsExactly(new Reserved(KEY_ID, "batch:" + batchId, 202));
        assertThat(fixture.quota()).containsExactly(
                new Reconciled(KEY_ID, "batch:" + batchId, 202),
                new Reconciled(KEY_ID, "batch-settle:" + batchId, 1_500_000 - 202));
    }

    @Test
    void anotherKeyCannotDownloadResults() {
        var fixture = fixture();
        String outputFileId = outputFileId(fixture, createdBatchId(fixture));

        int readBySettlement = fixture.batches().results;

        get(fixture, OTHER_RAW_KEY, "/v1/files/" + outputFileId + "/content").expectStatus().isNotFound();
        assertThat(fixture.batches().results).isEqualTo(readBySettlement);
    }

    @Test
    void aBatchFromAnUnknownFileIsNotFound() {
        var fixture = fixture();

        createBatch(fixture, RAW_KEY, "file-unknown").expectStatus().isNotFound();
    }

    @Test
    void aKeyWhoseBroughtProviderCredentialIsMissingCannotStartABatchOnTheGatewaysKey() {
        Fixture fixture = fixture();

        upload(fixture, OTHER_RAW_KEY, INPUT)
                .expectStatus().isBadRequest()
                .expectBody(String.class).value(body -> assertThat(body).contains("team-b-openai"));

        assertThat(fixture.batches().uploads).isEmpty();
    }

    private static WebTestClient.ResponseSpec createAttributedBatch(Fixture fixture, String inputFileId, String customer) {
        return fixture.client().post().uri("/v1/batches")
                .header("Authorization", "Bearer " + RAW_KEY)
                .header("X-Aether-Customer-Id", customer)
                .header("X-Aether-Feature-Id", "nightly-summaries")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("input_file_id", inputFileId, "endpoint", "/v1/chat/completions", "completion_window", "24h"))
                .exchange();
    }

    @Test
    void aBatchCreatedForACustomerAndFeatureIsBilledToThem() {
        var spend = new com.aether.gateway.quota.inmemory.InMemoryCustomerSpend();
        var budgets = new com.aether.gateway.quota.inmemory.InMemoryCustomerBudgetStore();
        budgets.save(KEY_ID, new com.aether.gateway.core.domain.CustomerBudgets(new BigDecimal("10"), Map.of()));
        var fixture = fixture(com.aether.gateway.core.port.IpAllowlistStorePort.EMPTY, budgets, spend);
        String batchId = createAttributedBatch(fixture, uploadedFileId(fixture), "acme").expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody().get("id").toString();

        get(fixture, RAW_KEY, "/v1/files/" + outputFileId(fixture, batchId) + "/content").expectStatus().isOk();

        assertThat(fixture.requestLog()).singleElement().satisfies(entry -> {
            assertThat(entry.customerId()).isEqualTo("acme");
            assertThat(entry.featureId()).isEqualTo("nightly-summaries");
        });
        assertThat(spend.spentThisMonth(KEY_ID, "acme")).isEqualByComparingTo("1.00");
    }

    @Test
    void aCustomerAlreadyOverItsBudgetCannotStartABatch() {
        var spend = new com.aether.gateway.quota.inmemory.InMemoryCustomerSpend();
        var budgets = new com.aether.gateway.quota.inmemory.InMemoryCustomerBudgetStore();
        budgets.save(KEY_ID, new com.aether.gateway.core.domain.CustomerBudgets(new BigDecimal("1"), Map.of()));
        spend.charge(KEY_ID, "acme", new BigDecimal("1"));
        var fixture = fixture(com.aether.gateway.core.port.IpAllowlistStorePort.EMPTY, budgets, spend);
        String fileId = uploadedFileId(fixture);

        createAttributedBatch(fixture, fileId, "acme").expectStatus().isEqualTo(429)
                .expectBody().jsonPath("$.title").isEqualTo("customer_budget_exceeded");
        createAttributedBatch(fixture, fileId, "globex").expectStatus().isOk();
    }

    @Test
    void anInvalidAttributionHeaderIsRefusedWith400() {
        var fixture = fixture();

        createAttributedBatch(fixture, uploadedFileId(fixture), "not valid!").expectStatus().isBadRequest()
                .expectBody().jsonPath("$.title").isEqualTo("invalid_attribution");
    }

    @Test
    void aBatchWhoseEstimateExceedsTheRemainingBudgetIsRefusedWhenCreated() {
        var fixture = fixture();
        String fileId = upload(fixture, SMALL_RAW_KEY, INPUT).expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody().get("id").toString();

        createBatch(fixture, SMALL_RAW_KEY, fileId).expectStatus().isEqualTo(429)
                .expectBody().jsonPath("$.title").isEqualTo("budget_exceeded");
        assertThat(fixture.reserved()).isEmpty();
    }

    @Test
    void aBatchThatEndsWithoutResultsGivesItsReservationBack() {
        var fixture = fixture();
        String batchId = createdBatchId(fixture);
        fixture.batches().finalStatus = "failed";

        get(fixture, RAW_KEY, "/v1/batches/" + batchId).expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("failed");
        get(fixture, RAW_KEY, "/v1/batches/" + batchId).expectStatus().isOk();

        assertThat(fixture.quota()).containsExactly(
                new Reconciled(KEY_ID, "batch:" + batchId, 202),
                new Reconciled(KEY_ID, "batch-settle:" + batchId, -202));
        assertThat(fixture.requestLog()).isEmpty();
    }

    private static Fixture fixtureThatCannotStoreJobs() {
        STORE.set(new InMemoryBatchStore() {
            @Override
            public void saveJob(com.aether.gateway.core.domain.batch.BatchJob job) {
                throw new IllegalStateException("the store is down");
            }
        });
        return fixture();
    }

    @Test
    void anAcceptedBatchThatCannotBeStoredIsCancelledAtItsProviderAndGivesItsReservationBack() {
        var fixture = fixtureThatCannotStoreJobs();

        createBatch(fixture, RAW_KEY, uploadedFileId(fixture)).expectStatus().is5xxServerError();

        assertThat(fixture.batches().cancelled).containsExactly("batch-up-1");
        assertThat(fixture.quota()).extracting(Reconciled::tokens).containsExactlyInAnyOrder(202L, -202L);
    }

    /** Its provider may bill for it, so it stays charged at its estimate. */
    @Test
    void anAcceptedBatchThatCanBeNeitherStoredNorCancelledStaysCharged() {
        var fixture = fixtureThatCannotStoreJobs();
        fixture.batches().beforeCancelling = () -> {
            throw new BatchProviderException(503, "down");
        };

        createBatch(fixture, RAW_KEY, uploadedFileId(fixture)).expectStatus().is5xxServerError();

        assertThat(fixture.quota()).extracting(Reconciled::tokens).containsExactly(202L);
    }

    @Test
    void aProviderThatDoesNotAnswerTheCancellationDoesNotKeepTheClientWaiting() {
        var fixture = fixtureThatCannotStoreJobs();
        var providerAnswers = new java.util.concurrent.CountDownLatch(1);
        fixture.controller().cancelPatience = java.time.Duration.ofMillis(200);
        fixture.batches().beforeCancelling = () -> {
            try {
                providerAnswers.await(1, java.util.concurrent.TimeUnit.MINUTES);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        };

        createBatch(fixture, RAW_KEY, uploadedFileId(fixture)).expectStatus().is5xxServerError();

        assertThat(fixture.batches().cancelled).as("still being asked").isEmpty();
        assertThat(fixture.quota()).extracting(Reconciled::tokens).containsExactly(202L);
        providerAnswers.countDown();
    }

    @Test
    void anAcceptedBatchThatWasDoneBeforeItCouldBeCancelledStaysCharged() {
        var fixture = fixtureThatCannotStoreJobs();
        fixture.batches().statusWhenCancelled = "completed";

        createBatch(fixture, RAW_KEY, uploadedFileId(fixture)).expectStatus().is5xxServerError();

        assertThat(fixture.quota()).extracting(Reconciled::tokens).containsExactly(202L);
    }

    @Test
    void anAcceptedBatchOfWhichSomeWasDoneWhenItWasCancelledStaysCharged() {
        var fixture = fixtureThatCannotStoreJobs();
        fixture.batches().doneWhenCancelled = 1;

        createBatch(fixture, RAW_KEY, uploadedFileId(fixture)).expectStatus().is5xxServerError();

        assertThat(fixture.batches().cancelled).containsExactly("batch-up-1");
        assertThat(fixture.quota()).extracting(Reconciled::tokens).containsExactly(202L);
    }

    @Test
    void aBatchItsProviderRefusesGivesItsReservationBackOnce() {
        var fixture = fixture();
        String fileId = uploadedFileId(fixture);
        fixture.batches().beforeCreating = () -> {
            throw new BatchProviderException(503, "down");
        };

        createBatch(fixture, RAW_KEY, fileId).expectStatus().is5xxServerError();

        assertThat(fixture.reserved()).singleElement().satisfies(reserved -> assertThat(reserved.tokens()).isEqualTo(202));
        assertThat(fixture.quota()).extracting(Reconciled::tokens).containsExactlyInAnyOrder(202L, -202L);
    }

    /** The provider has the batch by then, so it is stored and settled when it ends like any other. */
    @Test
    void aBatchWhoseClientLeavesWhileItIsCreatedIsCreatedAllTheSame() throws InterruptedException {
        SCHEDULER.set(Schedulers.boundedElastic());
        var fixture = fixture();
        String fileId = uploadedFileId(fixture);
        var creating = new java.util.concurrent.CountDownLatch(1);
        var clientLeft = new java.util.concurrent.CountDownLatch(1);
        var interrupted = new java.util.concurrent.atomic.AtomicBoolean();
        fixture.batches().beforeCreating = () -> {
            creating.countDown();
            try {
                clientLeft.await(20, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                interrupted.set(true);
            }
        };
        var exchange = org.springframework.mock.web.server.MockServerWebExchange.from(
                org.springframework.mock.http.server.reactive.MockServerHttpRequest.post("/v1/batches")
                        .header("Authorization", "Bearer " + RAW_KEY));
        var client = fixture.controller().createBatch(Map.of("input_file_id", fileId), exchange).subscribe();
        assertThat(creating.await(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

        client.dispose();
        clientLeft.countDown();

        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
        while (STORE.get().jobsForKey(KEY_ID, 10).isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(2);
        }
        assertThat(STORE.get().jobsForKey(KEY_ID, 10)).singleElement()
                .satisfies(job -> assertThat(job.reservedTokens()).isEqualTo(202));
        assertThat(interrupted).isFalse();
        assertThat(fixture.quota()).extracting(Reconciled::tokens).containsExactly(202L);
    }

    @Test
    void theBackgroundPollerSettlesAFinishedBatchNobodyAskedAbout() {
        var fixture = fixture();
        String batchId = createdBatchId(fixture);

        assertThat(fixture.controller().pollUnsettled(10)).isEqualTo(1);
        assertThat(fixture.controller().pollUnsettled(10)).isZero();

        assertThat(fixture.requestLog()).singleElement().satisfies(entry -> assertThat(entry.traceId()).isEqualTo(batchId));
        get(fixture, RAW_KEY, "/v1/batches/" + batchId).expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("completed");
        assertThat(fixture.requestLog()).hasSize(1);
    }

    @Test
    void theProvidersErrorFileIsRelayedUnderAGatewayId() {
        var fixture = fixture();
        fixture.batches().errorFile = "file-up-err";
        String batchId = createdBatchId(fixture);

        String errorFileId = get(fixture, RAW_KEY, "/v1/batches/" + batchId).expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody().get("error_file_id").toString();

        assertThat(errorFileId).startsWith("file-").isNotEqualTo("file-up-err");
        get(fixture, RAW_KEY, "/v1/files/" + errorFileId + "/content").expectStatus().isOk();
        get(fixture, OTHER_RAW_KEY, "/v1/files/" + errorFileId + "/content").expectStatus().isNotFound();
        assertThat(fixture.requestLog()).hasSize(1);
    }

    @Test
    void aKeysBatchesAreListedNewestFirstInOpenAiShape() {
        var fixture = fixture();
        String first = createdBatchId(fixture);
        createdBatchId(fixture);

        get(fixture, RAW_KEY, "/v1/batches?limit=1").expectStatus().isOk()
                .expectBody()
                .jsonPath("$.object").isEqualTo("list")
                .jsonPath("$.data.length()").isEqualTo(1)
                .jsonPath("$.has_more").isEqualTo(true);
        get(fixture, RAW_KEY, "/v1/batches").expectStatus().isOk()
                .expectBody().jsonPath("$.data.length()").isEqualTo(2)
                .jsonPath("$.data[1].id").isEqualTo(first);
        get(fixture, OTHER_RAW_KEY, "/v1/batches").expectStatus().isOk()
                .expectBody().jsonPath("$.data.length()").isEqualTo(0);
    }

    @Test
    void aProviderWhoseBreakerIsOpenIsSkippedWhenChoosingWhereABatchRuns() {
        var fixture = fixture();

        upload(fixture, RAW_KEY, INPUT.replace("\"gpt\"", "\"guarded\"")).expectStatus().isOk();

        assertThat(fixture.batches().uploads.get("file-up-0")).contains("\"model\":\"gpt-4o-mini\"");
    }

    @Test
    void aProviderWithoutAFileApiGetsTheLinesAsRequestsAndItsResultsComeBackInOpenAiFormat() {
        var fixture = fixture();
        String fileId = upload(fixture, RAW_KEY, INPUT.replace("\"gpt\"", "\"claude\"")).expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody().get("id").toString();
        String batchId = createBatch(fixture, RAW_KEY, fileId).expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody().get("id").toString();

        assertThat(fixture.nativeBatches().received).extracting(BatchRequest::customId).containsExactly("a", "b");
        assertThat(fixture.nativeBatches().received.getFirst().request().model()).isEqualTo("claude-haiku");
        assertThat(fixture.nativeBatches().received.getFirst().request().messages().getFirst().content()).isEqualTo("hi");

        fixture.nativeBatches().status = "completed";
        String outputFileId = outputFileId(fixture, batchId);
        String output = get(fixture, RAW_KEY, "/v1/files/" + outputFileId + "/content").expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();

        List<String> lines = output.lines().toList();
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0)).contains("\"custom_id\":\"a\"", "\"status_code\":200", "\"content\":\"hello\"",
                "\"prompt_tokens\":10", "\"error\":null");
        assertThat(lines.get(1)).contains("\"custom_id\":\"b\"", "\"response\":null", "\"code\":\"invalid_request\"",
                "\"message\":\"too long\"");
        assertThat(fixture.requestLog()).singleElement().satisfies(entry -> {
            assertThat(entry.provider()).isEqualTo("anthropic");
            assertThat(entry.inputTokens()).isEqualTo(10);
            assertThat(entry.outputTokens()).isEqualTo(5);
        });
    }

    private static final String ANTHROPIC_BATCH = """
            {"requests":[
              {"custom_id":"a","params":{"model":"gpt","max_tokens":50,"messages":[{"role":"user","content":"hi"}]}},
              {"custom_id":"b","params":{"model":"gpt","max_tokens":50,"messages":[{"role":"user","content":"yo"}]}}
            ]}
            """;

    private static String line(String alias, String fields) {
        return "{\"custom_id\":\"a\",\"method\":\"POST\",\"url\":\"/v1/chat/completions\",\"body\":{\"model\":\"" + alias
                + "\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]" + fields + "}}\n";
    }

    @Test
    void aBatchForAProviderWithItsOwnFormatNamesTheParametersItsLinesLose() {
        upload(fixture(), RAW_KEY, line("claude", ",\"seed\":7,\"user\":\"u-1\"") + line("claude", ",\"frequency_penalty\":0.5"))
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Ignored-Parameters", "frequency_penalty,seed,user");
    }

    @Test
    void aBatchForAProviderWithItsOwnFormatIsRefusedWhenALineAsksForSeveralAnswers() {
        upload(fixture(), RAW_KEY, line("claude", "") + line("claude", ",\"n\":2"))
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.title").isEqualTo("unsupported_parameter")
                .jsonPath("$.detail").value((String detail) -> assertThat(detail).contains("'n'").contains("anthropic"));
    }

    @Test
    void aStrictBatchIsRefusedRatherThanLosingAParameter() {
        var parts = new MultipartBodyBuilder();
        parts.part("purpose", "batch");
        parts.part("file", line("claude", ",\"seed\":7").getBytes(StandardCharsets.UTF_8)).filename("input.jsonl");
        fixture().client().post().uri("/v1/files")
                .header("Authorization", "Bearer " + RAW_KEY)
                .header("X-Aether-Strict-Parameters", "true")
                .body(BodyInserters.fromMultipartData(parts.build()))
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.title").isEqualTo("unsupported_parameter")
                .jsonPath("$.detail").value((String detail) -> assertThat(detail).contains("seed"));
    }

    @Test
    void aBatchFileAProviderReadsItselfIsPassedOnWholeSoNothingIsReported() {
        Fixture fixture = fixture();

        upload(fixture, RAW_KEY, line("gpt", ",\"n\":2,\"user\":\"u-1\""))
                .expectStatus().isOk().expectHeader().doesNotExist("X-Aether-Ignored-Parameters");

        assertThat(fixture.batches().uploads.values().iterator().next()).contains("\"n\":2").contains("\"user\":\"u-1\"");
    }

    @Test
    void anAnthropicMessageBatchNamesTheParametersItLosesToo() {
        createAnthropicBatch(fixture(), """
                {"requests":[{"custom_id":"a","params":{"model":"claude","max_tokens":10,"metadata":{"user_id":"u"},
                  "messages":[{"role":"user","content":"hi"}]}}]}""")
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Ignored-Parameters", "metadata");
    }

    @ParameterizedTest
    @ValueSource(strings = {"claude", "gpt"})
    void anAnthropicMessageBatchIsRefusedWhenALineAsksForSomethingNoAnswerCouldShowIsMissing(String route) {
        createAnthropicBatch(fixture(), """
                {"requests":[{"custom_id":"a","params":{"model":"%s","max_tokens":10,"n":2,"functions":[{"name":"f"}],
                  "messages":[{"role":"user","content":"hi"}]}}]}""".formatted(route))
                .expectStatus().isBadRequest()
                .expectBody(String.class).value(body -> assertThat(body).contains("'functions', 'n'"));
    }

    @Test
    void aStrictBatchAsksTheProviderAboutAStrictRequestAndNamesIt() {
        var parts = new MultipartBodyBuilder();
        parts.part("purpose", "batch");
        parts.part("file", line("claude", ",\"temperature\":1.7").getBytes(StandardCharsets.UTF_8)).filename("input.jsonl");

        upload(fixture(), RAW_KEY, line("claude", ",\"temperature\":1.7")).expectStatus().isOk();
        fixture().client().post().uri("/v1/files")
                .header("Authorization", "Bearer " + RAW_KEY)
                .header("X-Aether-Strict-Parameters", "true")
                .body(BodyInserters.fromMultipartData(parts.build()))
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.detail").value((String detail) -> assertThat(detail).contains("temperature").contains("anthropic"));
    }

    private static WebTestClient.ResponseSpec createAnthropicBatch(Fixture fixture, String body) {
        return fixture.client().post().uri("/v1/messages/batches")
                .header("x-api-key", RAW_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange();
    }

    @Test
    void anAnthropicMessageBatchIsAcceptedWithAnXApiKeyAndAnsweredInAnthropicShape() {
        var fixture = fixture();

        createAnthropicBatch(fixture, ANTHROPIC_BATCH).expectStatus().isOk()
                .expectBody()
                .jsonPath("$.type").isEqualTo("message_batch")
                .jsonPath("$.id").value(id -> assertThat(id.toString()).startsWith("batch_"))
                .jsonPath("$.processing_status").isEqualTo("in_progress")
                .jsonPath("$.request_counts.processing").isEqualTo(2);

        String sent = fixture.batches().uploads.get("file-up-0");
        assertThat(sent.lines()).hasSize(2);
        assertThat(sent).contains("\"custom_id\":\"a\"", "\"model\":\"gpt-4o-mini\"", "\"max_tokens\":50", "\"content\":\"hi\"");
    }

    @Test
    void anEndedAnthropicMessageBatchReportsItsResultsInAnthropicFormat() {
        var fixture = fixture();
        String batchId = createAnthropicBatch(fixture, ANTHROPIC_BATCH.replace("\"gpt\"", "\"claude\"")).expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody().get("id").toString();
        fixture.nativeBatches().status = "completed";

        fixture.client().get().uri("/v1/messages/batches/" + batchId).header("x-api-key", RAW_KEY).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.processing_status").isEqualTo("ended")
                .jsonPath("$.request_counts.succeeded").isEqualTo(1)
                .jsonPath("$.request_counts.errored").isEqualTo(1)
                .jsonPath("$.results_url").isEqualTo("/v1/messages/batches/" + batchId + "/results");

        String results = fixture.client().get().uri("/v1/messages/batches/" + batchId + "/results").header("x-api-key", RAW_KEY)
                .exchange().expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();

        List<String> lines = results.lines().toList();
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0)).contains("\"custom_id\":\"a\"", "\"type\":\"succeeded\"", "\"type\":\"message\"", "\"text\":\"hello\"");
        assertThat(lines.get(1)).contains("\"custom_id\":\"b\"", "\"type\":\"errored\"", "\"message\":\"too long\"");
        assertThat(fixture.requestLog()).hasSize(1);
    }

    @Test
    void anotherKeyCannotSeeOrCancelAnAnthropicMessageBatch() {
        var fixture = fixture();
        String batchId = createAnthropicBatch(fixture, ANTHROPIC_BATCH).expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody().get("id").toString();

        fixture.client().get().uri("/v1/messages/batches/" + batchId).header("x-api-key", OTHER_RAW_KEY).exchange()
                .expectStatus().isNotFound();
        fixture.client().post().uri("/v1/messages/batches/" + batchId + "/cancel").header("x-api-key", OTHER_RAW_KEY).exchange()
                .expectStatus().isNotFound();
        fixture.client().post().uri("/v1/messages/batches/" + batchId + "/cancel").header("x-api-key", RAW_KEY).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.processing_status").isEqualTo("canceling");
        fixture.client().get().uri("/v1/messages/batches").header("x-api-key", RAW_KEY).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.data.length()").isEqualTo(1)
                .jsonPath("$.data[0].type").isEqualTo("message_batch");
    }

    @Test
    void anAnthropicMessageBatchWithoutRequestsIsRefused() {
        var fixture = fixture();

        createAnthropicBatch(fixture, "{\"requests\":[]}").expectStatus().isBadRequest();
    }

    @Test
    void aSettledBatchRecordsItsUsageAndCostForOperators() {
        var fixture = fixture();
        String batchId = createdBatchId(fixture);

        fixture.controller().pollUnsettled(10);

        assertThat(STORE.get().usage(batchId)).get().satisfies(usage -> {
            assertThat(usage.inputTokens()).isEqualTo(1_000_000);
            assertThat(usage.outputTokens()).isEqualTo(500_000);
            assertThat(usage.costUsd()).isEqualByComparingTo("1.00");
        });
    }

    @Test
    void anAnthropicMessageBatchOnAnOpenAiProviderReportsItsResultsInAnthropicFormat() {
        var fixture = fixture();
        fixture.batches().output = """
                {"id":"r1","custom_id":"a","response":{"status_code":200,"request_id":"q1","body":{"object":"chat.completion","model":"gpt-4o-mini","choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"mock batch reply"}}],"usage":{"prompt_tokens":10,"completion_tokens":12,"total_tokens":22}}},"error":null}
                """;
        String batchId = createAnthropicBatch(fixture, ANTHROPIC_BATCH).expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody().get("id").toString();
        fixture.client().get().uri("/v1/messages/batches/" + batchId).header("x-api-key", RAW_KEY).exchange().expectStatus().isOk();

        String results = fixture.client().get().uri("/v1/messages/batches/" + batchId + "/results").header("x-api-key", RAW_KEY)
                .exchange().expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();

        assertThat(results).contains("\"type\":\"succeeded\"", "\"text\":\"mock batch reply\"");
    }
}
