package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.PayloadLimits;
import com.aether.gateway.core.domain.receipt.ReceiptKeyRing;
import com.aether.gateway.core.domain.receipt.ReceiptSavingsLedger;
import com.aether.gateway.core.port.AuditExportPort;
import com.aether.gateway.core.port.GenAiTelemetryPort;
import com.aether.gateway.core.domain.tiering.HeuristicTierClassifier;
import com.aether.gateway.core.domain.tiering.TierMode;
import com.aether.gateway.core.domain.tiering.TierPolicy;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.router.routing.RoutingSource;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatCompletionControllerReceiptTest {

    private static final Usage USAGE = Usage.of(1000, 500);

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);
    private final ReceiptKeyRing ring = ReceiptKeyRing.generate("k1");
    private final AtomicReference<Usage> providerUsage = new AtomicReference<>(USAGE);
    private final ChatStreamUseCase chatStreamUseCase = mock(ChatStreamUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final AtomicReference<PayloadLimits> payloadLimits = new AtomicReference<>(PayloadLimits.NONE);
    private final ReceiptSavingsLedger ledger = new ReceiptSavingsLedger();

    private WebTestClient client(CacheDecision cacheDecision, ReceiptIssuer issuer) {
        return WebTestClient.bindToController(controller(cacheDecision, issuer)).build();
    }

    private ChatCompletionController controller(CacheDecision cacheDecision, ReceiptIssuer issuer) {
        IpRateLimitPort ipRateLimitPort = mock(IpRateLimitPort.class);
        when(ipRateLimitPort.tryConsume(anyString())).thenReturn(true);
        when(routingSource.routeFor(anyString())).thenReturn(Optional.empty());
        when(routingSource.routeFor("smart")).thenReturn(Optional.of(RouteConfig.tiered(
                "smart", new TierPolicy("smart-cheap", "smart-strong", TierMode.ACTIVE, new HeuristicTierClassifier(200, 4)))));
        when(routingSource.routeFor("smart-cheap")).thenReturn(Optional.of(
                new RouteConfig("smart-cheap", List.of(new ChainMember("small", "small-model", null)))));
        when(routingSource.routeFor("smart-strong")).thenReturn(Optional.of(
                new RouteConfig("smart-strong", List.of(new ChainMember("frontier", "frontier-model", null)))));
        when(routingSource.routeFor("plain")).thenReturn(Optional.of(
                new RouteConfig("plain", List.of(new ChainMember("frontier", "frontier-model", null)),
                        new com.aether.gateway.core.domain.RouteCacheConfig(true, java.util.OptionalDouble.empty(), java.time.Duration.ofHours(1), false))));
        when(routingSource.routeFor("lean")).thenReturn(Optional.of(
                new RouteConfig("lean", List.of(new ChainMember("frontier", "frontier-model", null)))
                        .withOptimise(new com.aether.gateway.core.domain.optimise.OptimisationSettings(256, true, false, null))));
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(costModelPort.pricingFor("small", "small-model")).thenReturn(Optional.of(
                new ModelPricing("small", "small-model", new BigDecimal("1"), new BigDecimal("2"))));
        when(costModelPort.pricingFor("frontier", "frontier-model")).thenReturn(Optional.of(
                new ModelPricing("frontier", "frontier-model", new BigDecimal("10"), new BigDecimal("20"))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(cacheDecision);
        when(chatCompletionUseCase.complete(any())).thenAnswer(invocation -> {
            ChatCompletionRequest request = invocation.getArgument(0);
            String provider = request.model().equals("smart-cheap") ? "small" : "frontier";
            return new ProviderResponse.Completion(new ChatCompletionResponse("r1", "chat.completion", 1L, provider + "-model",
                    List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "Paris"), "stop")), providerUsage.get()),
                    provider, 1, List.of(provider));
        });
        org.mockito.Mockito.doAnswer(invocation -> JdkFlowAdapter.publisherToFlowPublisher(Flux.just(
                new ProviderResponse.StreamChunk("s", 0, "Paris", false),
                new ProviderResponse.StreamChunk("s", 1, "", true, List.of(), "stop", providerUsage.get())))).when(chatStreamUseCase).stream(any());
        var controller = new ChatCompletionController(
                chatCompletionUseCase, chatStreamUseCase, mock(ApiKeyLookupPort.class), mock(QuotaPort.class),
                ipRateLimitPort, new TokenEstimator(12), cachePort, routingSource, mock(MetricsPort.class),
                mock(RequestLogPort.class), costModelPort, mock(PromptRegistryPort.class),
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF, new ChatCompletionDtoMapper(), Schedulers.immediate(),
                true, 0.94, TestSessionGates.unguarded(), GenAiTelemetryPort.NOOP, AuditExportPort.NOOP, keyId -> payloadLimits.get());
        controller.setReceiptSavingsLedger(ledger);
        if (issuer != null) {
            controller.setReceipts(issuer);
        }
        return controller;
    }

    private static ChatCompletionResponse response(String model) {
        return new ChatCompletionResponse("r1", "chat.completion", 1L, model,
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "Paris"), "stop")), USAGE);
    }

    private static String cachedBody() {
        var mapper = new ChatCompletionDtoMapper();
        return mapper.toJson(mapper.toDto(response("frontier-model")));
    }

    private static ChatCompletionRequestDto ask(String model) {
        return new ChatCompletionRequestDto(model, List.of(new ChatMessageDto("user", "What is  the capital of France?")), false, null, null, null);
    }

    private static ChatCompletionRequestDto askStreamed(String model) {
        return new ChatCompletionRequestDto(model, List.of(new ChatMessageDto("user", "What is  the capital of France?")), true, null, null, null);
    }

    private static JsonNode streamedReceipt(WebTestClient client, String model) {
        String body = client.post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(askStreamed(model)).exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist("X-Aether-Receipt")
                .returnResult(String.class).getResponseBody().collectList().block().stream()
                .collect(java.util.stream.Collectors.joining("\n"));
        var json = JsonMapper.builder().build();
        return java.util.Arrays.stream(body.split("\n"))
                .map(line -> line.startsWith("data:") ? line.substring(5) : line)
                .filter(line -> line.contains("\"aether\""))
                .map(json::readTree)
                .map(chunk -> chunk.get("aether").get("receipt"))
                .reduce((first, second) -> second)
                .orElseThrow();
    }

    @Test
    void aStreamedResponseCarriesItsVerifiableReceiptOnTheFinalAetherChunk() {
        JsonNode receipt = streamedReceipt(client(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> true)), "smart");

        assertVerifies(receipt);
        assertThat(money(receipt, "cost_usd")).isEqualByComparingTo("0.002");
        assertThat(money(receipt, "cost_without_gateway_usd")).isEqualByComparingTo("0.02");
        assertThat(receipt.get("tier").asString()).isEqualTo("cheap");
        assertThat(receipt.get("served_model").asString()).isEqualTo("small-model");
        assertThat(receipt.get("cache").asString()).isEqualTo("miss");
    }

    @Test
    void aStreamedCacheHitsReceiptCostsNothingAndSavesTheWholeCounterfactual() {
        JsonNode receipt = streamedReceipt(client(new CacheDecision.ExactHit("e1", cachedBody()), new ReceiptIssuer(ring, keyId -> true)), "plain");

        assertVerifies(receipt);
        assertThat(money(receipt, "cost_usd")).isZero();
        assertThat(money(receipt, "cost_saved_usd")).isEqualByComparingTo("0.02");
        assertThat(receipt.get("tokens_saved").asLong()).isEqualTo(1500);
        assertThat(receipt.get("cache").asString()).isEqualTo("exact");
    }

    private JsonNode receiptInStream(String body) {
        var json = JsonMapper.builder().build();
        return java.util.Arrays.stream(body.split("\n"))
                .map(line -> line.startsWith("data:") ? line.substring(5) : line)
                .filter(line -> line.contains("\"receipt\""))
                .map(json::readTree)
                .map(event -> event.findValue("receipt"))
                .reduce((first, second) -> second)
                .orElseThrow();
    }

    @Test
    void aStreamedResponsesApiCallCarriesItsReceiptOnTheCompletedEvent() {
        var controller = controller(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> true));
        String body = WebTestClient.bindToController(new com.aether.gateway.proxy.web.responses.ResponsesController(controller)).build()
                .post().uri("/v1/responses").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\":\"smart\",\"input\":\"What is the capital of France?\",\"stream\":true}").exchange()
                .expectStatus().isOk()
                .returnResult(String.class).getResponseBody().collectList().block().stream()
                .collect(java.util.stream.Collectors.joining("\n"));

        JsonNode receipt = receiptInStream(body);
        assertVerifies(receipt);
        assertThat(receipt.get("tier").asString()).isEqualTo("cheap");
    }

    @Test
    void aStreamedAnthropicMessagesCallCarriesItsReceiptOnTheMessageDelta() {
        var controller = controller(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> true));
        String body = WebTestClient.bindToController(new com.aether.gateway.proxy.web.anthropic.AnthropicMessagesController(
                        controller, mock(ApiKeyLookupPort.class), mock(QuotaPort.class),
                        mock(com.aether.gateway.core.port.TokenCountUseCase.class), new ChatCompletionDtoMapper(), true)).build()
                .post().uri("/v1/messages").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\":\"plain\",\"max_tokens\":64,\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"What is the capital of France?\"}]}")
                .exchange()
                .expectStatus().isOk()
                .returnResult(String.class).getResponseBody().collectList().block().stream()
                .collect(java.util.stream.Collectors.joining("\n"));

        JsonNode receipt = receiptInStream(body);
        assertVerifies(receipt);
        assertThat(receipt.get("route_alias").asString()).isEqualTo("plain");
    }

    @Test
    void aStreamWithoutReceiptsHasNoReceiptOnItsAetherChunk() {
        String body = client(new CacheDecision.Miss(), null).post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(askStreamed("plain")).exchange()
                .expectStatus().isOk()
                .returnResult(String.class).getResponseBody().collectList().block().toString();

        assertThat(body).contains("\"aether\"").doesNotContain("receipt");
    }

    @Test
    void theReceiptIsAlsoInTheBodyWhenConfigured() {
        var result = client(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> true, true)).post().uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(ask("plain")).exchange()
                .expectStatus().isOk()
                .returnResult(String.class);
        JsonNode body = JsonMapper.builder().build().readTree(result.getResponseBody().collectList().block().stream()
                .collect(java.util.stream.Collectors.joining()));

        assertThat(body.get("aether").get("receipt")).isEqualTo(decode(result.getResponseHeaders().getFirst("X-Aether-Receipt")));
        assertThat(body.get("choices").get(0).get("message").get("content").asString()).isEqualTo("Paris");
    }

    @Test
    void theBodyCarriesNoReceiptByDefault() {
        client(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> true)).post().uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(ask("plain")).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.aether").doesNotExist();
    }

    @Test
    void payloadTrimmingCountsTheTrimmedTokensAsSavedAndPricesThemOnTheRequestedModel() {
        payloadLimits.set(new PayloadLimits(null, null, PayloadLimits.OverLimitAction.TRIM, 1));
        String oldResult = "x".repeat(4000);
        var request = new ChatCompletionRequestDto("plain", List.of(
                new ChatMessageDto("user", "read the log"),
                new ChatMessageDto("assistant", "", List.of(new ToolCallDto(null, "c1", "function", new FunctionCallDto("read", "{}"))), null),
                new ChatMessageDto("tool", oldResult, null, "c1"),
                new ChatMessageDto("user", "now summarise it")), false, null, null, null);

        var headers = client(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> true)).post().uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(request).exchange()
                .expectStatus().isOk()
                .returnResult(String.class).getResponseHeaders();
        JsonNode receipt = decode(headers.getFirst("X-Aether-Receipt"));
        long tokensTrimmed = Long.parseLong(headers.getFirst("X-Aether-Trimmed-Bytes")) / 4;

        assertThat(receipt.get("tokens_saved").asLong()).isEqualTo(tokensTrimmed);
        assertThat(money(receipt, "cost_saved_usd")).isEqualByComparingTo(
                new BigDecimal(tokensTrimmed).multiply(new BigDecimal("10")).divide(new BigDecimal("1000000")));
        assertThat(receipt.get("optimizations_applied").toString()).contains("payload_trim");
    }

    @Test
    void everyIssuedReceiptIsTotalledForItsKey() {
        var client = client(new CacheDecision.ExactHit("e1", cachedBody()), new ReceiptIssuer(ring, keyId -> true));

        exchange(client, "plain", null);
        exchange(client, "plain", null);

        assertThat(ledger.snapshot()).singleElement().satisfies(key -> {
            assertThat(key.receipts()).isEqualTo(2);
            assertThat(key.costSavedUsd()).isEqualByComparingTo("0.04");
            assertThat(key.tokensSaved()).isEqualTo(3000);
        });
    }

    @Test
    void noReceiptMeansNothingIsTotalled() {
        exchange(client(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> false)), "plain", null);

        assertThat(ledger.snapshot()).isEmpty();
    }

    private JsonNode receipt(WebTestClient client, String model) {
        return decode(exchange(client, model, null).getFirst("X-Aether-Receipt"));
    }

    private static org.springframework.http.HttpHeaders exchange(WebTestClient client, String model, String forcedTier) {
        var request = client.post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON);
        if (forcedTier != null) {
            request = request.header("X-Aether-Tier", forcedTier);
        }
        return request.bodyValue(ask(model)).exchange()
                .expectStatus().isOk()
                .returnResult(String.class).getResponseHeaders();
    }

    private static JsonNode decode(String header) {
        assertThat(header).isNotNull();
        return JsonMapper.builder().build().readTree(new String(Base64.getUrlDecoder().decode(header), StandardCharsets.UTF_8));
    }

    @Test
    void aTieredReceiptsSavingIsTheSameFigureAsTheTierSavingsHeader() {
        providerUsage.set(Usage.withCache(200, 500, 0, 800));
        var client = client(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> true));
        when(costModelPort.pricingFor("frontier", "frontier-model")).thenReturn(Optional.of(new ModelPricing(
                "frontier", "frontier-model", new BigDecimal("10"), new BigDecimal("20"), BigDecimal.ZERO, new BigDecimal("1"), null)));

        var headers = exchange(client, "smart", null);
        JsonNode receipt = decode(headers.getFirst("X-Aether-Receipt"));

        assertThat(money(receipt, "cost_saved_usd")).isEqualByComparingTo(headers.getFirst("X-Aether-Tier-Savings-USD"));
        assertThat(money(receipt, "cost_without_gateway_usd"))
                .isEqualByComparingTo(new BigDecimal(headers.getFirst("X-Aether-Cost-USD")).add(new BigDecimal(headers.getFirst("X-Aether-Tier-Savings-USD"))));
    }

    @Test
    void aForcedStrongTierReceiptListsNoTierOptimisationAndNoSaving() {
        var headers = exchange(client(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> true)), "smart", "strong");
        JsonNode receipt = decode(headers.getFirst("X-Aether-Receipt"));

        assertThat(receipt.get("tier").asString()).isEqualTo("strong");
        assertThat(receipt.get("optimizations_applied").toString()).doesNotContain("tier");
        assertThat(money(receipt, "cost_saved_usd")).isEqualByComparingTo("0");
        assertThat(headers.getFirst("X-Aether-Tier-Savings-USD")).isEqualTo("0");
    }

    private static BigDecimal money(JsonNode receipt, String field) {
        return new BigDecimal(receipt.get(field).asString());
    }

    @Test
    void receiptsAreOffByDefault() {
        client(new CacheDecision.Miss(), null).post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(ask("plain")).exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist("X-Aether-Receipt");
    }

    @Test
    void aKeyThatHasNotOptedInGetsNoReceipt() {
        client(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> false)).post().uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(ask("plain")).exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist("X-Aether-Receipt");
    }

    @Test
    void aCacheHitCostsNothingAndSavesTheWholeCounterfactual() {
        JsonNode receipt = receipt(client(new CacheDecision.ExactHit("e1", cachedBody()), new ReceiptIssuer(ring, keyId -> true)), "plain");

        assertThat(money(receipt, "cost_usd")).isZero();
        assertThat(money(receipt, "cost_without_gateway_usd")).isEqualByComparingTo("0.02");
        assertThat(money(receipt, "cost_saved_usd")).isEqualByComparingTo("0.02");
        assertThat(receipt.get("tokens_saved").asLong()).isEqualTo(1500);
        assertThat(receipt.get("cache").asString()).isEqualTo("exact");
        assertThat(receipt.get("optimizations_applied").toString()).isEqualTo("[\"cache\"]");
        verify(chatCompletionUseCase, never()).complete(any());
    }

    @Test
    void aCacheHitsCounterfactualPricesThePromptCacheReadTokensAtTheCacheReadRate() {
        var mapper = new ChatCompletionDtoMapper();
        String body = mapper.toJson(mapper.toDto(new ChatCompletionResponse("r1", "chat.completion", 1L, "frontier-model",
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "Paris"), "stop")), Usage.withCache(200, 500, 0, 800))));
        var client = client(new CacheDecision.ExactHit("e1", body), new ReceiptIssuer(ring, keyId -> true));
        when(costModelPort.pricingFor("frontier", "frontier-model")).thenReturn(Optional.of(new ModelPricing(
                "frontier", "frontier-model", new BigDecimal("10"), new BigDecimal("20"), BigDecimal.ZERO, new BigDecimal("1"), null)));

        JsonNode receipt = receipt(client, "plain");

        assertThat(money(receipt, "cost_without_gateway_usd")).isEqualByComparingTo("0.0128");
    }

    @Test
    void aTieredRequestShowsItsSavingAgainstTheStrongTier() {
        JsonNode receipt = receipt(client(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> true)), "smart");

        assertThat(money(receipt, "cost_usd")).isEqualByComparingTo("0.002");
        assertThat(money(receipt, "cost_without_gateway_usd")).isEqualByComparingTo("0.02");
        assertThat(money(receipt, "cost_saved_usd")).isEqualByComparingTo("0.018");
        assertThat(receipt.get("requested_model").asString()).isEqualTo("smart");
        assertThat(receipt.get("served_model").asString()).isEqualTo("small-model");
        assertThat(receipt.get("route_alias").asString()).isEqualTo("smart");
        assertThat(receipt.get("tier").asString()).isEqualTo("cheap");
        assertThat(receipt.get("cache").asString()).isEqualTo("miss");
        assertThat(receipt.get("fallback_used").asBoolean()).isFalse();
        assertThat(receipt.get("optimizations_applied").toString()).isEqualTo("[\"tier\"]");
    }

    @Test
    void theReceiptIsSignedByTheActiveKey() {
        JsonNode receipt = receipt(client(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> true)), "plain");

        assertThat(receipt.get("signing_key_id").asString()).isEqualTo("k1");
        assertThat(receipt.get("signature").asString()).isNotBlank();
        assertThat(receipt.get("receipt_id").asString()).startsWith("rcpt_");
    }

    @Test
    void theRoutesAppliedCostOptimisationsAreListedOnTheReceipt() {
        JsonNode receipt = receipt(client(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> true)), "lean");

        assertThat(receipt.get("optimizations_applied").toString()).isEqualTo("[\"output_cap\",\"whitespace\"]");
    }

    @Test
    void aNonStreamedResponsesApiCallCarriesAVerifiableReceipt() {
        var controller = controller(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> true));
        String header = WebTestClient.bindToController(new com.aether.gateway.proxy.web.responses.ResponsesController(controller)).build()
                .post().uri("/v1/responses").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\":\"smart\",\"input\":\"What is the capital of France?\"}").exchange()
                .expectStatus().isOk()
                .returnResult(String.class).getResponseHeaders().getFirst("X-Aether-Receipt");

        assertVerifies(header);
        assertThat(decode(header).get("tier").asString()).isEqualTo("cheap");
    }

    @Test
    void aNonStreamedAnthropicMessagesCallCarriesAVerifiableReceipt() {
        var controller = controller(new CacheDecision.Miss(), new ReceiptIssuer(ring, keyId -> true));
        String header = WebTestClient.bindToController(new com.aether.gateway.proxy.web.anthropic.AnthropicMessagesController(
                        controller, mock(ApiKeyLookupPort.class), mock(QuotaPort.class),
                        mock(com.aether.gateway.core.port.TokenCountUseCase.class), new ChatCompletionDtoMapper(), true)).build()
                .post().uri("/v1/messages").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\":\"plain\",\"max_tokens\":64,\"messages\":[{\"role\":\"user\",\"content\":\"What is the capital of France?\"}]}")
                .exchange()
                .expectStatus().isOk()
                .returnResult(String.class).getResponseHeaders().getFirst("X-Aether-Receipt");

        assertVerifies(header);
        assertThat(decode(header).get("route_alias").asString()).isEqualTo("plain");
    }

    private void assertVerifies(String header) {
        assertVerifies(decode(header));
    }

    private void assertVerifies(JsonNode json) {
        var receipt = new com.aether.gateway.core.domain.receipt.Receipt(
                json.get("receipt_id").asString(), money(json, "cost_usd"), money(json, "cost_without_gateway_usd"),
                json.get("tokens_saved").asLong(), money(json, "cost_saved_usd"), text(json, "requested_model"),
                text(json, "served_model"), text(json, "route_alias"), text(json, "tier"), text(json, "ab_arm"),
                json.get("cache").asString(), json.get("fallback_used").asBoolean(),
                java.util.stream.StreamSupport.stream(json.get("optimizations_applied").spliterator(), false).map(JsonNode::asString).toList());
        assertThat(ring.verify(new com.aether.gateway.core.domain.receipt.SignedReceipt(
                receipt, json.get("signing_key_id").asString(), json.get("signature").asString()))).isTrue();
    }

    private static String text(JsonNode json, String field) {
        return json.get(field).isNull() ? null : json.get(field).asString();
    }
}
