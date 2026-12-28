package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.AuditExportPort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.GenAiTelemetryPort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.PayloadLimitsPort;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.proxy.web.anthropic.AnthropicMessagesController;
import com.aether.gateway.proxy.web.responses.ResponsesController;
import com.aether.gateway.router.routing.RoutingSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.http.codec.json.JacksonJsonDecoder;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What a caller learns about the parameters of its request, on all three chat APIs. */
class ChatCompletionControllerParametersTest {

    private static final String IGNORED = "X-Aether-Ignored-Parameters";
    private static final String STRICT = "X-Aether-Strict-Parameters";
    private static final String RAW_KEY = "sk-test";
    private static final JsonMapper SNAKE = JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

    private final ChatCompletionUseCase chat = mock(ChatCompletionUseCase.class, CALLS_REAL_METHODS);
    private final ChatStreamUseCase stream = mock(ChatStreamUseCase.class, CALLS_REAL_METHODS);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private WebTestClient client;

    @BeforeEach
    void gateway() {
        var keys = mock(ApiKeyLookupPort.class);
        when(keys.findByRawKey(RAW_KEY)).thenReturn(Optional.of(new ApiKeyContext("6a2f4c1e-0000-4000-8000-000000000208", null, null, null)));
        when(quotaPort.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false));
        var routing = mock(RoutingSource.class);
        when(routing.routeFor("chat")).thenReturn(Optional.of(new RouteConfig("chat", List.of(new ChainMember("mock-primary", "m", 100)),
                new RouteCacheConfig(true, OptionalDouble.empty(), Duration.ofMinutes(5), true, false))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        var costs = mock(CostModelPort.class);
        when(costs.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        providerIgnores();
        var controller = new ChatCompletionController(chat, stream, keys, quotaPort, mock(IpRateLimitPort.class), new TokenEstimator(12),
                cachePort, routing, mock(MetricsPort.class), mock(RequestLogPort.class), costs, mock(PromptRegistryPort.class),
                keyId -> PiiPolicy.OFF, new ChatCompletionDtoMapper(), Schedulers.immediate(), false, 0.94, TestSessionGates.unguarded(),
                GenAiTelemetryPort.NOOP, AuditExportPort.NOOP, PayloadLimitsPort.NONE);
        client = WebTestClient.bindToController(controller,
                        new AnthropicMessagesController(controller, keys, quotaPort, request -> Optional.empty(), new ChatCompletionDtoMapper(), false),
                        new ResponsesController(controller))
                .httpMessageCodecs(codecs -> {
                    codecs.defaultCodecs().jacksonJsonDecoder(new JacksonJsonDecoder(SNAKE));
                    codecs.defaultCodecs().jacksonJsonEncoder(new JacksonJsonEncoder(SNAKE));
                })
                .build();
    }

    private void providerIgnores(RequestParameter... ignored) {
        when(chat.complete(any())).thenReturn(new ProviderResponse.Completion(
                new ChatCompletionResponse("msg_1", "chat.completion", 1L, "m",
                        List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "done"), "stop")), Usage.of(3, 2)),
                "mock-primary", 1, List.of("mock-primary"), 1, Set.of(ignored)));
        when(stream.stream(any())).thenReturn(new AttributedStream() {
            @Override
            public Optional<StreamAttribution> attribution() {
                return Optional.of(new StreamAttribution("mock-primary", 1, List.of("mock-primary"), 1, Set.of(ignored)));
            }

            @Override
            public void subscribe(Flow.Subscriber<? super ProviderResponse.StreamChunk> subscriber) {
                JdkFlowAdapter.publisherToFlowPublisher(Flux.just(new ProviderResponse.StreamChunk("s", 0, "done", true))).subscribe(subscriber);
            }
        });
    }

    private WebTestClient.ResponseSpec post(String fields, String... header) {
        return send("/v1/chat/completions", "{\"model\":\"chat\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]" + fields + "}", header);
    }

    private WebTestClient.ResponseSpec send(String uri, String body, String... header) {
        var request = client.post().uri(uri).header("Authorization", "Bearer " + RAW_KEY).contentType(MediaType.APPLICATION_JSON);
        if (header.length == 2) {
            request.header(header[0], header[1]);
        }
        return request.bodyValue(body).exchange();
    }

    private ChatCompletionRequest routed() {
        ArgumentCaptor<ChatCompletionRequest> captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(chat).complete(captor.capture());
        return captor.getValue();
    }

    private String stored() {
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(cachePort).store(anyString(), any(), body.capture(), any(), any());
        return body.getValue();
    }

    @Test
    void penaltiesBiasesAndParallelToolCallsReachTheRouter() {
        post(",\"frequency_penalty\":0.5,\"presence_penalty\":-0.5,\"logit_bias\":{\"50256\":-100},\"parallel_tool_calls\":false")
                .expectStatus().isOk().expectHeader().doesNotExist(IGNORED);

        assertThat(routed().options().frequencyPenalty()).isEqualTo(0.5);
        assertThat(routed().options().presencePenalty()).isEqualTo(-0.5);
        assertThat(routed().options().logitBias()).isEqualTo(Map.of("50256", -100));
        assertThat(routed().options().parallelToolCalls()).isFalse();
        assertThat(routed().options().strict()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"frequency_penalty\":2.5", "\"presence_penalty\":-3", "\"logit_bias\":{\"1\":101}", "\"logit_bias\":{\"1\":0.5}",
            "\"logit_bias\":{\"1\":\"ban\"}", "\"logit_bias\":[1]"})
    void aValueOutsideTheApisRangeIsABadRequest(String field) {
        post("," + field).expectStatus().isBadRequest().expectBody().jsonPath("$.title").isEqualTo("invalid_request");
    }

    @Test
    void theHeaderNamesWhatTheProviderAndTheGatewayIgnoredInAlphabeticalOrder() {
        providerIgnores(RequestParameter.SEED, RequestParameter.FREQUENCY_PENALTY);

        post(",\"seed\":7,\"frequency_penalty\":0.5,\"user\":\"u-1\",\"prediction\":{\"type\":\"content\"}")
                .expectStatus().isOk().expectHeader().valueEquals(IGNORED, "frequency_penalty,prediction,seed,user");
    }

    @Test
    void aStreamNamesThemInItsHeadersToo() {
        providerIgnores(RequestParameter.TOP_K);

        post(",\"stream\":true,\"top_k\":5,\"user\":\"u-1\"").expectStatus().isOk().expectHeader().valueEquals(IGNORED, "top_k,user");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"user\":null", "\"n\":1", "\"logprobs\":false", "\"top_logprobs\":0", "\"store\":false", "\"metadata\":{}",
            "\"stream_options\":{\"include_usage\":true}", "\"thinking\":{\"type\":\"disabled\"}", "\"service_tier\":\"auto\"", "\"modalities\":[\"text\"]", "\"functions\":[]",
            "\"n\":1.0", "\"n\":1e0", "\"top_logprobs\":0.0", "\"top_logprobs\":-0.0"})
    void aFieldThatAsksForNothingIsNotReported(String field) {
        post("," + field).expectStatus().isOk().expectHeader().doesNotExist(IGNORED);
    }

    @Test
    void anUnknownFieldIsReportedByNameUnlessItsNameCannotGoInAHeader() {
        post(",\"repetition_penalty\":1.1,\"bad name\\r\\nX-Evil: 1\":true")
                .expectStatus().isOk().expectHeader().valueEquals(IGNORED, "repetition_penalty,unnamed_field").expectHeader().doesNotExist("X-Evil");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"x\"", "7", "[1]", "{\"user\":\"u-1\"}"})
    void aFieldNamedLikeTheGatewaysOwnBookkeepingIsReportedLikeAnyOther(String value) {
        post(",\"other_fields\":" + value).expectStatus().isOk().expectHeader().valueEquals(IGNORED, "other_fields");
    }

    @Test
    void aFieldNamedLikeTheGatewaysOwnBookkeepingDoesNotHideAnother() {
        post(",\"user\":\"u-1\",\"other_fields\":{\"n\":2},\"prediction\":{\"a\":1}")
                .expectStatus().isOk().expectHeader().valueEquals(IGNORED, "other_fields,prediction,user");
    }

    @Test
    void aBiasWrittenAsAWholeDecimalNumberIsThatNumber() {
        post(",\"logit_bias\":{\"1\":-100.0}").expectStatus().isOk();

        assertThat(routed().options().logitBias()).isEqualTo(Map.of("1", -100));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/v1/chat/completions|\"stop\":[{\"a\":1}]", "/v1/chat/completions|\"stop\":{\"a\":[1]}", "/v1/chat/completions|\"stop\":[null]",
            "/v1/chat/completions|\"logit_bias\":{\"1\":1e999}", "/v1/chat/completions|\"logit_bias\":{\"1\":99999999999}",
            "/v1/chat/completions|\"thinking\":\"on\"", "/v1/chat/completions|\"thinking\":{\"type\":{}}",
            "/v1/chat/completions|\"metadata\":{},\"metadata\":{\"a\":1}", "/v1/chat/completions|\"response_format\":{\"type\":{}}",
            "/v1/messages|\"stop_sequences\":[{\"a\":1}]", "/v1/messages/count_tokens|\"stop_sequences\":[{\"a\":1}]",
            "/v1/messages/count_tokens|\"tools\":[{\"name\":{}}]", "/v1/messages|\"thinking\":{\"type\":{}}", "/v1/messages|\"thinking\":\"on\"",
            "/v1/messages|\"tool_choice\":{\"type\":{}}", "/v1/messages|\"other_fields\":{\"a\":1}", "/v1/messages|\"tools\":[{\"name\":{}}]",
            "/v1/responses|\"reasoning\":{\"summary\":\"auto\"},\"reasoning.summary\":\"auto\"", "/v1/responses|\"reasoning\":{\"effort\":{}}",
            "/v1/responses|\"text\":{\"verbosity\":\"low\"},\"text.verbosity\":\"low\"", "/v1/responses|\"text\":{\"format\":{\"type\":{}}}",
            "/v1/responses|\"tools\":[{\"type\":\"function\",\"name\":\"f\",\"description\":{}}]", "/v1/responses|\"tool_choice\":{\"name\":{}}"})
    void noFieldACallerSendsIsAnInternalError(String uriAndField) {
        String[] parts = uriAndField.split("\\|");
        String prompt = parts[0].endsWith("responses") ? "\"input\":\"hi\"" : "\"max_tokens\":9,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]";

        send(parts[0], "{\"model\":\"chat\"," + prompt + "," + parts[1] + "}")
                .expectStatus().value(status -> assertThat(status).isIn(200, 400));
    }

    @Test
    void theResponsesApiReportsANestedFieldOnceHoweverItIsWritten() {
        send("/v1/responses", "{\"model\":\"chat\",\"input\":\"hi\",\"reasoning\":{\"summary\":\"auto\"},\"reasoning.summary\":null,\"text\":\"low\"}")
                .expectStatus().isOk().expectHeader().valueEquals(IGNORED, "reasoning.summary,text");
    }

    @Test
    void theHeaderStaysShortWhateverTheClientSends() {
        StringBuilder fields = new StringBuilder();
        for (int i = 0; i < 500; i++) {
            fields.append(",\"field_").append(i).append("\":1");
        }

        String header = post(fields.toString()).expectStatus().isOk().returnResult(String.class).getResponseHeaders().getFirst(IGNORED);

        assertThat(header.split(",")).hasSize(21).endsWith("and_480_more");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"n\":2", "\"logprobs\":true", "\"top_logprobs\":3", "\"n\":1.5", "\"n\":\"1\"", "\"n\":1e999", "\"functions\":[{\"name\":\"f\"}]"})
    void aParameterWhoseAbsenceTheCallerCouldNotNoticeIsRefusedNamingItAndTheProviders(String field) {
        String name = field.substring(1, field.indexOf('"', 1));

        post("," + field).expectStatus().isBadRequest().expectBody()
                .jsonPath("$.title").isEqualTo("unsupported_parameter")
                .jsonPath("$.detail").value((String detail) -> assertThat(detail).contains(name).contains("mock-primary"));
        verify(quotaPort, never()).checkAndReserve(any(), anyString(), anyLong());
    }

    @Test
    void aCallerWithoutAKeyLearnsNothingAboutTheProviders() {
        client.post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\":\"chat\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}],\"n\":2}")
                .exchange().expectStatus().isUnauthorized();
    }

    @Test
    void strictParametersTravelWithTheRequest() {
        post(",\"seed\":7", STRICT, "true").expectStatus().isOk();

        assertThat(routed().options().strict()).isTrue();
    }

    @Test
    void strictParametersRefuseAFieldTheGatewayDoesNotForwardBeforeAnythingIsReserved() {
        post(",\"user\":\"u-1\"", STRICT, "true").expectStatus().isBadRequest().expectBody()
                .jsonPath("$.title").isEqualTo("unsupported_parameter")
                .jsonPath("$.detail").value((String detail) -> assertThat(detail).contains("user"));
        verify(quotaPort, never()).checkAndReserve(any(), anyString(), anyLong());
    }

    @Test
    void theStrictHeaderIsTrueOrFalse() {
        post(",\"user\":\"u-1\"", STRICT, "false").expectStatus().isOk();
        post("", STRICT, "yes").expectStatus().isBadRequest().expectBody()
                .jsonPath("$.title").isEqualTo("invalid_request")
                .jsonPath("$.detail").value((String detail) -> assertThat(detail).contains(STRICT));
    }

    @Test
    void aCacheHitStillSaysWhatItsAnswerWasGeneratedWithout() {
        providerIgnores(RequestParameter.SEED);
        post(",\"seed\":7").expectStatus().isOk();
        String body = stored();
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.ExactHit("entry-1", body));

        post(",\"seed\":7,\"user\":\"u-1\"").expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Cache", "EXACT_HIT")
                .expectHeader().valueEquals(IGNORED, "seed,user")
                .expectBody().jsonPath("$.aether_ignored_parameters").doesNotExist();
    }

    @Test
    void aSemanticHitOnlyNamesParametersThisRequestSet() {
        providerIgnores(RequestParameter.SEED);
        post(",\"seed\":7").expectStatus().isOk();
        String body = stored();
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.SemanticHit("entry-1", body, 0.97));

        post("").expectStatus().isOk().expectHeader().doesNotExist(IGNORED);
    }

    @Test
    void aStreamedAnswerIsCachedWithWhatItIgnored() {
        providerIgnores(RequestParameter.TOP_K);
        post(",\"stream\":true,\"top_k\":5").expectStatus().isOk().expectBody(String.class).returnResult();

        assertThat(stored()).contains("\"aether_ignored_parameters\":[\"top_k\"]");
    }

    @Test
    void anAnswerThatIgnoredNothingIsCachedAsItAlwaysWas() {
        post("").expectStatus().isOk();

        assertThat(stored()).doesNotContain("ignored");
    }

    @Test
    void theAnthropicApiMapsParallelToolUseAndReportsWhatIsNotForwarded() {
        send("/v1/messages", """
                {"model":"chat","max_tokens":10,"messages":[{"role":"user","content":"hi"}],"metadata":{"user_id":"u"},
                 "tools":[{"name":"f","input_schema":{"type":"object"}}],
                 "tool_choice":{"type":"auto","disable_parallel_tool_use":true},"thinking":{"type":"adaptive"}}""")
                .expectStatus().isOk().expectHeader().valueEquals(IGNORED, "metadata,thinking");

        assertThat(routed().options().parallelToolCalls()).isFalse();
    }

    @Test
    void theResponsesApiMapsParallelToolCallsAndReportsWhatIsNotForwarded() {
        send("/v1/responses", """
                {"model":"chat","input":"hi","parallel_tool_calls":false,"truncation":"auto","store":false,"include":[]}""")
                .expectStatus().isOk().expectHeader().valueEquals(IGNORED, "truncation");

        assertThat(routed().options().parallelToolCalls()).isFalse();
    }

    @Test
    void theAnthropicApiAnswersAStrictRefusalInItsOwnErrorShape() {
        send("/v1/messages", "{\"model\":\"chat\",\"max_tokens\":10,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}],\"metadata\":{\"user_id\":\"u\"}}",
                STRICT, "true")
                .expectStatus().isBadRequest().expectBody().jsonPath("$.error.type").isEqualTo("invalid_request_error");
    }
}
