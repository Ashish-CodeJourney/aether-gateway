package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.batch.BatchCounts;
import com.aether.gateway.core.domain.batch.ProviderBatch;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.AuditExportPort;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.GenAiTelemetryPort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.PayloadLimitsPort;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.observability.inmemory.InMemoryBatchStore;
import com.aether.gateway.proxy.web.anthropic.AnthropicMessagesController;
import com.aether.gateway.proxy.web.batch.BatchController;
import com.aether.gateway.proxy.web.responses.ResponsesController;
import com.aether.gateway.router.routing.RoutingSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.http.codec.json.JacksonJsonDecoder;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.BodyInserters;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A request the gateway cannot read is the caller's mistake, never an internal error, and never half applied without a word. */
class MalformedRequestTest {

    private static final String RAW_KEY = "sk-test";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JsonMapper SNAKE = JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
    private static final int BODIES_PER_ENDPOINT = 400;

    private final ChatCompletionUseCase chat = mock(ChatCompletionUseCase.class, CALLS_REAL_METHODS);
    private WebTestClient client;

    @BeforeEach
    void gateway() {
        var keys = mock(ApiKeyLookupPort.class);
        when(keys.findByRawKey(RAW_KEY)).thenReturn(Optional.of(new ApiKeyContext("6a2f4c1e-0000-4000-8000-000000000208", null, null, null)));
        var quota = mock(QuotaPort.class);
        when(quota.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false));
        var cache = mock(CachePort.class);
        when(cache.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        var routing = mock(RoutingSource.class);
        when(routing.routeFor("chat")).thenReturn(Optional.of(new RouteConfig("chat", List.of(new ChainMember("mock-primary", "m", 100)),
                new RouteCacheConfig(true, OptionalDouble.empty(), Duration.ofMinutes(5), true, false))));
        var adapter = mock(ProviderAdapter.class);
        var batches = mock(BatchCapability.class);
        when(batches.create(any(), any(), any())).thenReturn(new ProviderBatch("b-1", "in_progress", null, new BatchCounts(1, 0, 0)));
        when(adapter.batches()).thenReturn(Optional.of(batches));
        when(adapter.batches(any())).thenReturn(Optional.of(batches));
        when(routing.adapterFor("mock-primary")).thenReturn(Optional.of(adapter));
        var costs = mock(CostModelPort.class);
        when(costs.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        var addresses = mock(IpRateLimitPort.class);
        when(addresses.tryConsume(anyString())).thenReturn(true);
        var embeddings = mock(EmbeddingUseCase.class);
        when(embeddings.embed(any())).thenReturn(new EmbeddingOutcome.Success(
                new EmbeddingResponse("m", List.of(new Embedding(0, List.of(0.5f))), 1), "mock-primary", "m", 1, List.of("mock-primary")));
        when(chat.complete(any())).thenReturn(new ProviderResponse.Completion(
                new ChatCompletionResponse("msg_1", "chat.completion", 1L, "m",
                        List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "done"), "stop")), Usage.of(3, 2)),
                "mock-primary", 1, List.of("mock-primary"), 1, Set.of()));
        var stream = mock(ChatStreamUseCase.class, CALLS_REAL_METHODS);
        when(stream.stream(any())).thenReturn(oneChunk());

        var controller = new ChatCompletionController(chat, stream, keys, quota, addresses, new TokenEstimator(12), cache, routing,
                mock(MetricsPort.class), mock(RequestLogPort.class), costs, mock(PromptRegistryPort.class), keyId -> PiiPolicy.OFF,
                new ChatCompletionDtoMapper(), Schedulers.immediate(), false, 0.94, TestSessionGates.unguarded(), GenAiTelemetryPort.NOOP,
                AuditExportPort.NOOP, PayloadLimitsPort.NONE);
        client = WebTestClient.bindToController(controller,
                        new AnthropicMessagesController(controller, keys, quota, request -> Optional.empty(), new ChatCompletionDtoMapper(), false),
                        new ResponsesController(controller),
                        new EmbeddingsController(embeddings, new RequestAdmission(keys, quota, addresses, false), keyId -> PiiPolicy.OFF,
                                mock(MetricsPort.class), mock(RequestLogPort.class), costs, Schedulers.immediate(), GenAiTelemetryPort.NOOP),
                        new BatchController(keys, routing, new InMemoryBatchStore(), costs, quota, mock(RequestLogPort.class), Instant::now,
                                Schedulers.immediate()))
                .httpMessageCodecs(codecs -> {
                    codecs.defaultCodecs().jacksonJsonDecoder(new JacksonJsonDecoder(SNAKE));
                    codecs.defaultCodecs().jacksonJsonEncoder(new JacksonJsonEncoder(SNAKE));
                })
                .build();
    }

    private static AttributedStream oneChunk() {
        return new AttributedStream() {
            @Override
            public Optional<StreamAttribution> attribution() {
                return Optional.of(new StreamAttribution("mock-primary", 1, List.of("mock-primary"), 1, Set.of()));
            }

            @Override
            public void subscribe(Flow.Subscriber<? super ProviderResponse.StreamChunk> subscriber) {
                JdkFlowAdapter.publisherToFlowPublisher(Flux.just(new ProviderResponse.StreamChunk("s", 0, "done", true))).subscribe(subscriber);
            }
        };
    }

    private WebTestClient.ResponseSpec send(String uri, String body) {
        return client.post().uri(uri).header("Authorization", "Bearer " + RAW_KEY).contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
    }

    private WebTestClient.ResponseSpec upload(String jsonl) {
        var parts = new MultipartBodyBuilder();
        parts.part("purpose", "batch");
        parts.part("file", jsonl.getBytes(StandardCharsets.UTF_8)).filename("input.jsonl");
        return client.post().uri("/v1/files").header("Authorization", "Bearer " + RAW_KEY)
                .body(BodyInserters.fromMultipartData(parts.build())).exchange();
    }

    private void isABadRequestNaming(String field, WebTestClient.ResponseSpec response) {
        String body = new String(response.expectStatus().isBadRequest().expectBody().returnResult().getResponseBody(), StandardCharsets.UTF_8);
        assertThat(body).contains("invalid_request").contains(field);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{} | messages",
            "{\"model\":\"chat\"} | messages",
            "{\"model\":\"chat\",\"messages\":null} | messages",
            "{\"model\":\"chat\",\"messages\":[]} | messages",
            "{\"model\":\"chat\",\"messages\":[null]} | messages[0]",
            "{\"model\":\"chat\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"},null]} | messages[1]",
            "{\"model\":\"chat\",\"messages\":[{\"role\":\"assistant\",\"tool_calls\":[null]}]} | tool_calls[0]",
            "{\"model\":\"chat\",\"messages\":[{\"role\":\"assistant\",\"content\":\"a\",\"thinking_blocks\":[null]}]} | thinking_blocks[0]",
            "{\"model\":\"chat\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"image\",\"source\":{\"type\":\"base64\"}}]}]} | source.data"})
    void aChatMessageThatIsNotThereIsNamed(String body, String field) {
        isABadRequestNaming(field, send("/v1/chat/completions", body));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"type\":\"image\"} | source",
            "{\"type\":\"image\",\"source\":null} | source",
            "{\"type\":\"image\",\"source\":\"x\"} | source",
            "{\"type\":\"image\",\"source\":{}} | source.data",
            "{\"type\":\"image\",\"source\":{\"type\":\"base64\",\"media_type\":\"image/png\"}} | source.data",
            "{\"type\":\"image\",\"source\":{\"type\":\"base64\",\"media_type\":\"image/png\",\"data\":{}}} | source.data",
            "{\"type\":\"image\",\"source\":{\"type\":\"base64\",\"data\":\"aGk=\"}} | source.media_type",
            "{\"type\":\"document\",\"source\":{\"type\":\"base64\",\"media_type\":[],\"data\":\"aGk=\"}} | source.media_type",
            "{\"type\":\"image\",\"source\":{\"type\":\"url\"}} | url",
            "{\"type\":\"tool_result\",\"content\":\"x\"} | tool_use_id"})
    void aContentBlockWithoutWhatItNeedsIsNamed(String block, String field) {
        String body = "{\"model\":\"chat\",\"max_tokens\":9,\"messages\":[{\"role\":\"user\",\"content\":[" + block + "]}]}";

        isABadRequestNaming(field, send("/v1/messages", body));
        isABadRequestNaming(field, send("/v1/messages/count_tokens", body));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/v1/messages | \"top_k\":5.5 | top_k", "/v1/messages | \"top_k\":\"5\" | top_k", "/v1/messages | \"top_k\":{} | top_k",
            "/v1/messages | \"temperature\":\"0.5\" | temperature", "/v1/messages | \"temperature\":true | temperature",
            "/v1/messages | \"top_p\":[0.5] | top_p", "/v1/messages | \"max_tokens\":9999999999 | max_tokens",
            "/v1/messages | \"max_tokens\":\"9\" | max_tokens", "/v1/messages/count_tokens | \"top_k\":\"5\" | top_k",
            "/v1/messages | \"tool_choice\":{\"type\":\"auto\",\"disable_parallel_tool_use\":\"yes\"} | disable_parallel_tool_use",
            "/v1/responses | \"temperature\":\"0.5\" | temperature", "/v1/responses | \"top_p\":\"0.5\" | top_p",
            "/v1/responses | \"max_output_tokens\":100.5 | max_output_tokens", "/v1/responses | \"max_output_tokens\":\"100\" | max_output_tokens",
            "/v1/responses | \"parallel_tool_calls\":\"no\" | parallel_tool_calls", "/v1/responses | \"reasoning\":{\"effort\":3} | reasoning.effort",
            "/v1/chat/completions | \"temperature\":{} | temperature"})
    void aParameterOfTheWrongTypeIsNamedRatherThanLeftOut(String uri, String parameter, String field) {
        isABadRequestNaming(field, send(uri, minimal(uri).replaceFirst("}$", "," + parameter + "}")));
    }

    private static String minimal(String uri) {
        return "/v1/responses".equals(uri) ? "{\"model\":\"chat\",\"input\":\"hi\"}"
                : "{\"model\":\"chat\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/v1/messages | \"max_tokens\":100.0,\"top_k\":5.0", "/v1/responses | \"max_output_tokens\":100.0",
            "/v1/chat/completions | \"max_tokens\":100.0,\"top_k\":5.0"})
    void aWholeDecimalIsThatInteger(String uri, String parameters) {
        send(uri, minimal(uri).replaceFirst("}$", "," + parameters + "}")).expectStatus().isOk();

        ArgumentCaptor<ChatCompletionRequest> routed = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(chat).complete(routed.capture());
        assertThat(routed.getValue().options().maxTokens()).isEqualTo(100);
        assertThat(routed.getValue().options().topK()).isEqualTo(parameters.contains("top_k") ? 5 : null);
    }

    /** The values are what the release before this check routed for the same bodies. A client that computes a budget can send a fraction. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "\"max_tokens\":100.7 | 100 | | ", "\"max_tokens\":7.5e0 | 7 | | ", "\"max_completion_tokens\":100.7 | 100 | | ",
            "\"top_k\":5.5 | | 5 | ", "\"top_k\":100.7 | | 100 | ",
            "\"seed\":7.5 | | | 7", "\"seed\":0.5 | | | 0", "\"seed\":2147483648.5 | | | 2147483648"})
    void chatStillCutsAFractionOffAnInteger(String parameter, Integer maxTokens, Integer topK, Long seed) {
        send("/v1/chat/completions", minimal("/v1/chat/completions").replaceFirst("}$", "," + parameter + "}")).expectStatus().isOk();

        ArgumentCaptor<ChatCompletionRequest> routed = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(chat).complete(routed.capture());
        assertThat(routed.getValue().options().maxTokens()).isEqualTo(maxTokens);
        assertThat(routed.getValue().options().topK()).isEqualTo(topK);
        assertThat(routed.getValue().options().seed()).isEqualTo(seed);
    }

    private static final String MESSAGES = """
            "messages":[{"role":"system","content":"s"},{"role":"user","content":[{"type":"text","text":"hi","cache_control":{"type":"ephemeral"}},
              {"type":"image_url","image_url":{"url":"data:image/png;base64,aGk="}},{"type":"file","file":{"file_data":"https://x.test/a.pdf"}}]},
              {"role":"assistant","content":null,"tool_calls":[{"id":"c1","type":"function","function":{"name":"f","arguments":"{}"}}],
               "thinking_blocks":[{"type":"thinking","thinking":"t","signature":"s"}]},
              {"role":"tool","tool_call_id":"c1","content":"42"}]""";
    private static final String CHAT = "{\"model\":\"chat\"," + MESSAGES + """
            ,"temperature":0.5,"top_p":0.9,"top_k":4,"max_tokens":50,"stop":["END"],"seed":7,"frequency_penalty":0.5,"presence_penalty":0.5,
             "logit_bias":{"1":5},"parallel_tool_calls":false,"reasoning_effort":"low","thinking":{"type":"enabled","budget_tokens":2048},
             "tools":[{"type":"function","function":{"name":"f","parameters":{"type":"object"}}}],"tool_choice":"auto","n":1,"user":"u",
             "response_format":{"type":"json_schema","json_schema":{"name":"a","strict":true,"schema":{"type":"object"}}},"stream":false,
             "stream_options":{"include_usage":true},"metadata":{"a":"b"}}""";
    private static final String CLAUDE = """
            {"model":"chat","max_tokens":50,"system":[{"type":"text","text":"s","cache_control":{"type":"ephemeral"}}],
             "messages":[{"role":"user","content":[{"type":"text","text":"hi"},{"type":"image","source":{"type":"base64","media_type":"image/png","data":"aGk="}},
               {"type":"document","source":{"type":"url","url":"https://x.test/a.pdf"}}]},
               {"role":"assistant","content":[{"type":"text","text":"a"},{"type":"tool_use","id":"t1","name":"f","input":{"a":1}}]},
               {"role":"user","content":[{"type":"tool_result","tool_use_id":"t1","content":[{"type":"text","text":"42"}]}]}],
             "temperature":0.5,"top_p":0.9,"top_k":4,"stop_sequences":["END"],"thinking":{"type":"enabled","budget_tokens":2048},
             "tools":[{"name":"f","description":"d","input_schema":{"type":"object"}}],
             "tool_choice":{"type":"tool","name":"f","disable_parallel_tool_use":true},"metadata":{"user_id":"u"},"stream":false}""";
    private static final String RESPONSES = """
            {"model":"chat","instructions":"s","input":[{"type":"message","role":"user","content":[{"type":"input_text","text":"hi"},
               {"type":"input_image","image_url":"https://x.test/a.png"},{"type":"input_file","file_data":"data:application/pdf;base64,aGk="}]},
               {"type":"function_call","call_id":"c1","name":"f","arguments":"{}"},{"type":"function_call_output","call_id":"c1","output":"42"}],
             "temperature":0.5,"top_p":0.9,"max_output_tokens":50,"reasoning":{"effort":"low","summary":"auto"},"parallel_tool_calls":false,
             "tools":[{"type":"function","name":"f","description":"d","parameters":{"type":"object"},"strict":true}],
             "tool_choice":{"type":"function","name":"f"},"text":{"format":{"type":"json_schema","name":"a","schema":{"type":"object"}},"verbosity":"low"},
             "store":false,"previous_response_id":null,"stream":false}""";
    private static final Map<String, String> VALID = Map.of(
            "/v1/chat/completions", CHAT,
            "/v1/messages", CLAUDE,
            "/v1/messages/count_tokens", CLAUDE,
            "/v1/responses", RESPONSES,
            "/v1/embeddings", "{\"model\":\"chat\",\"input\":[\"a\",\"b\"],\"encoding_format\":\"float\",\"dimensions\":8,\"user\":\"u\"}",
            "/v1/files", "{\"custom_id\":\"a\",\"method\":\"POST\",\"url\":\"/v1/chat/completions\",\"body\":" + CHAT + "}",
            "/v1/messages/batches", "{\"requests\":[{\"custom_id\":\"a\",\"params\":" + CLAUDE + "}]}",
            "/v1/batches", "{\"input_file_id\":\"FILE\",\"endpoint\":\"/v1/chat/completions\",\"completion_window\":\"24h\",\"metadata\":{\"a\":\"b\"}}");
    private static final List<String> VALUES = List.of("null", "{}", "[]", "[null]", "[[]]", "[{}]", "\"\"", "\" \"", "\"x\"", "\"1\"", "\"\\u0000\"",
            "true", "false", "0", "-1", "1", "5.0", "5.5", "1e999", "99999999999999999999", "{\"type\":{}}", "{\"type\":null}", "{\"a\":[{\"b\":null}]}",
            "\"data:;base64,\"", nested(40), nested(1500));

    private static String nested(int depth) {
        return "[".repeat(depth) + "]".repeat(depth);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v1/chat/completions", "/v1/messages", "/v1/messages/count_tokens", "/v1/responses", "/v1/embeddings", "/v1/files",
            "/v1/batches", "/v1/messages/batches"})
    void noBodyIsAnInternalError(String uri) {
        String valid = VALID.get(uri).replace("FILE", uri.equals("/v1/batches") ? uploadedFile() : "");
        answers(uri, valid, status -> assertThat(status).as("the body the others are made from").isEqualTo(200));
        Random random = new Random(208);
        for (int i = 0; i < BODIES_PER_ENDPOINT; i++) {
            String body = mutated(JSON.readTree(valid), random);
            answers(uri, body, status -> assertThat(status).as(body).isLessThan(500));
        }
    }

    private void answers(String uri, String body, java.util.function.Consumer<Integer> check) {
        (uri.equals("/v1/files") ? upload(body.replace("\n", " ")) : send(uri, body)).expectStatus().value(check::accept).expectBody().returnResult();
    }

    private String uploadedFile() {
        return JSON.readTree(upload(VALID.get("/v1/files").replace("\n", " ")).expectBody(String.class).returnResult().getResponseBody())
                .path("id").asString();
    }

    /** One or two changes anywhere in the tree: another value, a missing field, or a field given twice. */
    private static String mutated(JsonNode valid, Random random) {
        String placeholder = "@@";
        List<String> values = new ArrayList<>();
        int changes = 1 + random.nextInt(2);
        for (int change = 0; change < changes; change++) {
            List<JsonNode> containers = new ArrayList<>();
            collect(valid, containers);
            JsonNode target = containers.get(random.nextInt(containers.size()));
            String value = VALUES.get(random.nextInt(VALUES.size()));
            String marker = placeholder + values.size() + placeholder;
            if (target instanceof ArrayNode array && !array.isEmpty()) {
                array.set(random.nextInt(array.size()), marker);
                values.add(value);
            } else if (target instanceof ObjectNode object && !object.isEmpty()) {
                String field = List.copyOf(object.propertyNames()).get(random.nextInt(object.size()));
                switch (random.nextInt(4)) {
                    case 0 -> object.remove(field);
                    case 1 -> {
                        object.put(field + "@twice@" + values.size(), marker);
                        values.add(value);
                    }
                    default -> {
                        object.put(field, marker);
                        values.add(value);
                    }
                }
            }
        }
        String body = JSON.writeValueAsString(valid).replaceAll("@twice@\\d", "");
        for (int i = 0; i < values.size(); i++) {
            body = body.replace("\"" + placeholder + i + placeholder + "\"", values.get(i));
        }
        return body;
    }

    private static void collect(JsonNode node, List<JsonNode> containers) {
        if (node.isContainer() && !node.isEmpty()) {
            containers.add(node);
            node.valueStream().forEach(child -> collect(child, containers));
        }
    }
}
