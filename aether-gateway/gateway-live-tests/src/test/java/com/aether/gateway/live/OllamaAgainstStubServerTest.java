package com.aether.gateway.live;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.aether.gateway.live.LiveResult.Status.FAIL;
import static com.aether.gateway.live.LiveResult.Status.PASS;
import static com.aether.gateway.live.LiveResult.Status.SKIPPED;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The suite's Ollama entry, unchanged, against a local server replaying
 * what Ollama 0.40 sends on {@code /api/chat} and {@code /api/embed}
 * (bodies recorded from a real server). mock-provider cannot stand in for
 * Ollama, so this is what keeps the entry working in a build with no
 * Ollama installed; the nightly workflow runs it against the real thing.
 */
class OllamaAgainstStubServerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String NDJSON = "application/x-ndjson";

    private record Seen(String path, JsonNode body) {
    }

    private final List<Seen> seen = new CopyOnWriteArrayList<>();
    private MockWebServer ollama;
    private boolean callsTools = true;

    @BeforeEach
    void startStub() throws IOException {
        ollama = new MockWebServer();
        ollama.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                JsonNode body = JSON.readTree(request.getBody().readUtf8());
                seen.add(new Seen(request.getPath(), body));
                return "/api/embed".equals(request.getPath()) ? embed(body) : chat(body);
            }
        });
        ollama.start();
    }

    @AfterEach
    void stopStub() throws IOException {
        ollama.shutdown();
    }

    private MockResponse chat(JsonNode body) {
        String model = body.path("model").asString();
        if (model.equals(LiveChecks.UNKNOWN_MODEL)) {
            return json(404, "{\"error\":\"model '" + model + "' not found\"}");
        }
        if (body.path("stream").asBoolean()) {
            return new MockResponse().setHeader("Content-Type", NDJSON).setBody(String.join("\n",
                    "{\"model\":\"" + model + "\",\"message\":{\"role\":\"assistant\",\"content\":\"P\"},\"done\":false}",
                    "{\"model\":\"" + model + "\",\"message\":{\"role\":\"assistant\",\"content\":\"ONG\"},\"done\":false}",
                    "{\"model\":\"" + model + "\",\"message\":{\"role\":\"assistant\",\"content\":\"\"},\"done\":true,\"done_reason\":\"stop\","
                            + "\"prompt_eval_count\":36,\"prompt_eval_cached_count\":18,\"eval_count\":4}", ""));
        }
        String message = body.has("tools") && callsTools
                ? "{\"role\":\"assistant\",\"content\":\"\",\"tool_calls\":[{\"id\":\"call_feedvqgv\",\"function\":"
                        + "{\"index\":0,\"name\":\"get_weather\",\"arguments\":{\"city\":\"Paris\"}}}]}"
                : "{\"role\":\"assistant\",\"content\":\"Pong\"}";
        return json(200, "{\"model\":\"" + model + "\",\"message\":" + message + ",\"done\":true,\"done_reason\":\"stop\","
                + "\"prompt_eval_count\":36,\"prompt_eval_cached_count\":0,\"eval_count\":3}");
    }

    private static MockResponse embed(JsonNode body) {
        return json(200, "{\"model\":\"" + body.path("model").asString() + "\",\"embeddings\":[[0.01,-0.02,0.03]],\"prompt_eval_count\":4}");
    }

    private static MockResponse json(int status, String body) {
        return new MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json; charset=utf-8").setBody(body);
    }

    private LiveSuite suite(Map<String, String> extra) {
        var env = new java.util.HashMap<>(extra);
        env.put("AETHER_LIVE_PROVIDERS", "ollama");
        env.put("AETHER_LIVE_OLLAMA_BASE_URL", ollama.url("/").toString().replaceAll("/$", ""));
        return LiveSuite.live(env);
    }

    private static List<LiveResult> runAll(LiveSuite suite) {
        return suite.providers().stream()
                .flatMap(provider -> Arrays.stream(LiveCheck.values()).map(check -> suite.verify(provider, check)))
                .toList();
    }

    @Test
    void every_check_but_batch_passes_with_one_request_each_and_no_credential() {
        var suite = suite(Map.of("AETHER_LIVE_BATCH", "1"));

        List<LiveResult> results = runAll(suite);

        assertThat(results).extracting(LiveResult::check, LiveResult::status, LiveResult::detail).containsExactly(
                org.assertj.core.groups.Tuple.tuple(LiveCheck.CHAT, PASS, ""),
                org.assertj.core.groups.Tuple.tuple(LiveCheck.STREAMING, PASS, ""),
                org.assertj.core.groups.Tuple.tuple(LiveCheck.TOOL_CALL, PASS, ""),
                org.assertj.core.groups.Tuple.tuple(LiveCheck.ERROR, PASS, ""),
                org.assertj.core.groups.Tuple.tuple(LiveCheck.EMBEDDINGS, PASS, ""),
                org.assertj.core.groups.Tuple.tuple(LiveCheck.USAGE, PASS, ""),
                org.assertj.core.groups.Tuple.tuple(LiveCheck.BATCH, SKIPPED, "no batch API as configured"));
        assertThat(suite.requestsSent()).isEqualTo(6);
        assertThat(seen).extracting(Seen::path)
                .containsExactly("/api/chat", "/api/chat", "/api/chat", "/api/chat", "/api/embed", "/api/chat");
    }

    @Test
    void the_requests_name_the_pinned_models_and_cap_the_output() {
        runAll(suite(Map.of()));

        assertThat(seen.get(0).body().path("model").asString()).isEqualTo("qwen2.5:0.5b-instruct-q4_K_M");
        assertThat(seen.get(0).body().path("options").path("num_predict").asInt()).isEqualTo(LiveChecks.MAX_OUTPUT_TOKENS);
        assertThat(seen.get(4).body().path("model").asString()).isEqualTo("all-minilm:22m-l6-v2-fp16");
    }

    @Test
    void the_tool_is_offered_but_not_forced_because_ollama_cannot_force_one() {
        var suite = suite(Map.of());

        LiveResult result = suite.verify(suite.providers().getFirst(), LiveCheck.TOOL_CALL);

        assertThat(result.status()).as(result.detail()).isEqualTo(PASS);
        assertThat(seen).singleElement().satisfies(request -> {
            assertThat(request.body().path("tools")).hasSize(1);
            assertThat(request.body().has("tool_choice")).isFalse();
        });
    }

    @Test
    void a_model_that_answers_in_prose_instead_of_calling_the_tool_fails_the_tool_call_check() {
        callsTools = false;
        var suite = suite(Map.of());

        LiveResult result = suite.verify(suite.providers().getFirst(), LiveCheck.TOOL_CALL);

        assertThat(result.status()).isEqualTo(FAIL);
        assertThat(result.detail()).contains("no tool call").contains("cannot force a tool choice");
    }

    @Test
    void the_models_can_be_changed_from_the_environment() {
        runAll(suite(Map.of("AETHER_LIVE_OLLAMA_MODEL", "llama3.2:1b", "AETHER_LIVE_OLLAMA_EMBEDDING_MODEL", "nomic-embed-text:v1.5")));

        assertThat(seen.get(0).body().path("model").asString()).isEqualTo("llama3.2:1b");
        assertThat(seen.get(4).body().path("model").asString()).isEqualTo("nomic-embed-text:v1.5");
    }

    @Test
    void a_server_that_is_not_there_fails_every_check_with_its_address_and_is_never_skipped() throws IOException {
        var suite = suite(Map.of());
        String address = ollama.url("/").toString().replaceAll("/$", "");
        ollama.shutdown();

        List<LiveResult> results = runAll(suite);

        assertThat(results).filteredOn(result -> result.check() != LiveCheck.BATCH)
                .allSatisfy(result -> assertThat(result.status()).as(result.check().label()).isEqualTo(FAIL));
        assertThat(results.getFirst().detail()).contains("provider_unreachable").contains(address);
    }
}
