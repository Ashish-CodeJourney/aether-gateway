package com.aether.gateway.live;

import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.Usage;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.aether.gateway.live.LiveResult.Status.FAIL;
import static com.aether.gateway.live.LiveResult.Status.PASS;
import static com.aether.gateway.live.LiveResult.Status.SKIPPED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LiveSuiteTest {

    private static final List<LiveCheck> ONLINE_CHECKS =
            List.of(LiveCheck.CHAT, LiveCheck.STREAMING, LiveCheck.TOOL_CALL, LiveCheck.ERROR, LiveCheck.EMBEDDINGS, LiveCheck.USAGE);

    private static LiveSuite suiteFor(FakeProvider fake, Map<String, String> env) {
        return new LiveSuite(LiveEnv.of(env), List.of(fake.provider()));
    }

    private static Map<String, String> configuredWith(String name, String value) {
        var env = new HashMap<>(FakeProvider.CONFIGURED);
        env.put(name, value);
        return env;
    }

    private static LiveResult verify(FakeProvider fake, LiveCheck check) {
        LiveSuite suite = suiteFor(fake, FakeProvider.CONFIGURED);
        return suite.verify(suite.providers().getFirst(), check);
    }

    @Test
    void with_no_credentials_every_check_of_every_provider_is_skipped_and_nothing_is_sent() {
        var suite = LiveSuite.live(Map.of());

        List<LiveResult> results = suite.providers().stream()
                .flatMap(provider -> Arrays.stream(LiveCheck.values()).map(check -> suite.verify(provider, check)))
                .toList();

        assertThat(results).hasSize(LiveProviders.all().size() * LiveCheck.values().length);
        assertThat(results).allSatisfy(result -> assertThat(result.status()).isEqualTo(SKIPPED));
        assertThat(results).filteredOn(result -> result.provider().equals("bedrock"))
                .allSatisfy(result -> assertThat(result.detail())
                        .isEqualTo("not configured: set AETHER_LIVE_AWS_ACCESS_KEY_ID, AETHER_LIVE_AWS_SECRET_ACCESS_KEY"));
        assertThat(suite.requestsSent()).isZero();
    }

    @Test
    void an_unconfigured_provider_never_has_its_adapter_built() {
        var fake = new FakeProvider();
        var suite = suiteFor(fake, Map.of());

        Arrays.stream(LiveCheck.values()).forEach(check -> suite.verify(suite.providers().getFirst(), check));

        assertThat(fake.adaptersBuilt()).isZero();
    }

    @Test
    void a_healthy_provider_passes_chat_streaming_tool_call_error_embeddings_and_usage_with_one_request_each() {
        var fake = new FakeProvider();
        var suite = suiteFor(fake, FakeProvider.CONFIGURED);

        List<LiveResult> results = ONLINE_CHECKS.stream().map(check -> suite.verify(suite.providers().getFirst(), check)).toList();

        assertThat(results).extracting(LiveResult::status).containsOnly(PASS);
        assertThat(results).extracting(LiveResult::check).containsExactlyElementsOf(ONLINE_CHECKS);
        assertThat(suite.requestsSent()).isEqualTo(ONLINE_CHECKS.size());
        assertThat(fake.adaptersBuilt()).isEqualTo(1);
    }

    @Test
    void every_generation_request_is_capped_to_a_few_output_tokens() {
        var fake = new FakeProvider().withBatchApi();
        var suite = suiteFor(fake, configuredWith("AETHER_LIVE_BATCH", "1"));

        Arrays.stream(LiveCheck.values()).forEach(check -> suite.verify(suite.providers().getFirst(), check));

        assertThat(fake.chatRequests()).hasSize(6)
                .allSatisfy(request -> assertThat(request.options().maxTokens()).isEqualTo(64));
        assertThat(fake.embeddingRequests()).singleElement()
                .satisfies(request -> assertThat(request.inputs()).hasSize(1));
    }

    @Test
    void the_requests_use_the_model_named_in_the_environment() {
        var fake = new FakeProvider();
        var suite = suiteFor(fake, configuredWith("AETHER_LIVE_FAKE_MODEL", "cheaper-model"));

        suite.verify(suite.providers().getFirst(), LiveCheck.CHAT);

        assertThat(fake.chatRequests()).singleElement().satisfies(request -> assertThat(request.model()).isEqualTo("cheaper-model"));
    }

    @Test
    void the_tool_call_check_forces_the_tool_and_only_that_check_offers_one() {
        var fake = new FakeProvider();
        var suite = suiteFor(fake, FakeProvider.CONFIGURED);

        suite.verify(suite.providers().getFirst(), LiveCheck.CHAT);
        suite.verify(suite.providers().getFirst(), LiveCheck.TOOL_CALL);

        assertThat(fake.chatRequests().get(0).tools()).isEmpty();
        assertThat(fake.chatRequests().get(1).tools()).hasSize(1);
        assertThat(fake.chatRequests().get(1).toolChoice()).isEqualTo("\"required\"");
    }

    @Test
    void the_tool_call_check_asks_for_the_tool_without_forcing_it_on_a_provider_that_cannot_force_one() {
        var fake = new FakeProvider().withoutForcedToolChoice();

        LiveResult result = verify(fake, LiveCheck.TOOL_CALL);

        assertThat(result.status()).as(result.detail()).isEqualTo(PASS);
        assertThat(fake.chatRequests()).singleElement().satisfies(request -> {
            assertThat(request.tools()).hasSize(1);
            assertThat(request.toolChoice()).isNull();
            assertThat(request.messages().getFirst().content()).contains("get_weather");
        });
    }

    @Test
    void a_reply_without_a_tool_call_fails_the_tool_call_check_and_says_when_the_tool_was_not_forced() {
        var fake = new FakeProvider().withoutForcedToolChoice().answering(request ->
                FakeProvider.completion(new ChatMessage("assistant", "It is sunny."), "stop", Usage.of(9, 4)));

        LiveResult result = verify(fake, LiveCheck.TOOL_CALL);

        assertThat(result.status()).isEqualTo(FAIL);
        assertThat(result.detail()).isEqualTo(
                "the reply carries no tool call although the prompt asked for one; this provider cannot force a tool choice (finish_reason stop)");
    }

    @Test
    void a_required_variable_that_is_not_a_secret_is_left_readable_in_a_failure() {
        var unreachable = new LiveProvider("fake", List.of("AETHER_LIVE_FAKE_BASE_URL"), List.of(), "fake-model", false, null, false, true,
                (env, http) -> {
                    throw new IllegalStateException("connection refused: " + env.get("AETHER_LIVE_FAKE_BASE_URL").orElseThrow());
                });
        var suite = new LiveSuite(LiveEnv.of(Map.of("AETHER_LIVE_FAKE_BASE_URL", "http://localhost:11434")), List.of(unreachable));

        LiveResult result = suite.verify(unreachable, LiveCheck.CHAT);

        assertThat(result.detail()).isEqualTo("IllegalStateException: connection refused: http://localhost:11434");
    }

    @Test
    void the_batch_smoke_is_skipped_unless_it_is_opted_into() {
        var fake = new FakeProvider().withBatchApi();

        LiveResult result = verify(fake, LiveCheck.BATCH);

        assertThat(result.status()).isEqualTo(SKIPPED);
        assertThat(result.detail()).isEqualTo("opt-in: set AETHER_LIVE_BATCH=1");
        assertThat(fake.batchCalls()).isEmpty();
    }

    @Test
    void an_opted_in_batch_smoke_submits_one_line_reads_it_back_and_cancels_it() {
        var fake = new FakeProvider().withBatchApi();
        var suite = suiteFor(fake, configuredWith("AETHER_LIVE_BATCH", "1"));

        LiveResult result = suite.verify(suite.providers().getFirst(), LiveCheck.BATCH);

        assertThat(result.status()).as(result.detail()).isEqualTo(PASS);
        assertThat(fake.batchCalls()).containsExactly("create", "retrieve", "cancel");
    }

    @Test
    void an_opted_in_batch_smoke_is_skipped_for_a_provider_with_no_batch_api() {
        var fake = new FakeProvider();
        var suite = suiteFor(fake, configuredWith("AETHER_LIVE_BATCH", "1"));

        LiveResult result = suite.verify(suite.providers().getFirst(), LiveCheck.BATCH);

        assertThat(result.status()).isEqualTo(SKIPPED);
        assertThat(result.detail()).isEqualTo("no batch API as configured");
    }

    @Test
    void embeddings_are_skipped_for_a_provider_without_an_embeddings_api() {
        var fake = new FakeProvider().withoutEmbeddings();

        LiveResult result = verify(fake, LiveCheck.EMBEDDINGS);

        assertThat(result.status()).isEqualTo(SKIPPED);
        assertThat(result.detail()).isEqualTo("no embeddings API");
        assertThat(fake.embeddingRequests()).isEmpty();
    }

    @Test
    void embeddings_are_skipped_until_a_model_is_named_when_the_provider_has_no_default_one() {
        var fake = new FakeProvider().withoutDefaultEmbeddingModel();

        LiveResult result = verify(fake, LiveCheck.EMBEDDINGS);

        assertThat(result.status()).isEqualTo(SKIPPED);
        assertThat(result.detail()).isEqualTo("no default embedding model: set AETHER_LIVE_FAKE_EMBEDDING_MODEL");
    }

    @Test
    void a_provider_error_fails_the_check_with_its_code_status_and_message() {
        var fake = new FakeProvider().answering(request ->
                new ProviderResponse.ProviderError("model_not_found", "The model does not exist", 404, false));

        LiveResult result = verify(fake, LiveCheck.CHAT);

        assertThat(result.status()).isEqualTo(FAIL);
        assertThat(result.detail()).contains("model_not_found").contains("404").contains("The model does not exist");
    }

    @Test
    void the_error_check_asks_for_a_model_that_does_not_exist_and_passes_on_a_typed_client_error() {
        var fake = new FakeProvider();

        LiveResult result = verify(fake, LiveCheck.ERROR);

        assertThat(result.status()).as(result.detail()).isEqualTo(PASS);
        assertThat(fake.chatRequests()).singleElement().satisfies(request -> {
            assertThat(request.model()).isEqualTo("aether-live-no-such-model");
            assertThat(request.stream()).isFalse();
            assertThat(request.tools()).isEmpty();
        });
    }

    @Test
    void a_provider_that_answers_a_model_that_does_not_exist_fails_the_error_check() {
        var fake = new FakeProvider().answering(request ->
                FakeProvider.completion(new ChatMessage("assistant", "pong"), "stop", Usage.of(9, 3)));

        LiveResult result = verify(fake, LiveCheck.ERROR);

        assertThat(result.status()).isEqualTo(FAIL);
        assertThat(result.detail()).isEqualTo("the provider answered a request for a model that does not exist (aether-live-no-such-model)");
    }

    @Test
    void an_exception_where_a_provider_error_was_expected_fails_the_error_check() {
        var fake = new FakeProvider().answering(request -> {
            throw new IllegalStateException("could not read the error body");
        });

        LiveResult result = verify(fake, LiveCheck.ERROR);

        assertThat(result.status()).isEqualTo(FAIL);
        assertThat(result.detail()).isEqualTo("IllegalStateException: could not read the error body");
    }

    @Test
    void an_unknown_model_reported_as_a_server_or_retryable_error_fails_the_error_check() {
        var serverError = new FakeProvider().answering(request ->
                new ProviderResponse.ProviderError("provider_error", "500 Internal Server Error", 500, true));
        var unreachable = new FakeProvider().answering(request ->
                new ProviderResponse.ProviderError("provider_unreachable", "connection refused", 502, true));
        var retryableClientError = new FakeProvider().answering(request ->
                new ProviderResponse.ProviderError("provider_error", "404 Not Found", 404, true));

        assertThat(verify(serverError, LiveCheck.ERROR).status()).isEqualTo(FAIL);
        assertThat(verify(unreachable, LiveCheck.ERROR).detail())
                .isEqualTo("an unknown model should be refused with a 4xx client error, got provider error provider_unreachable (HTTP 502): connection refused");
        assertThat(verify(retryableClientError, LiveCheck.ERROR).detail())
                .startsWith("an unknown model was refused with a retryable error, which would send the request down the failover chain");
    }

    @Test
    void rejected_credentials_are_not_mistaken_for_a_model_error() {
        var unauthorized = new FakeProvider().answering(request ->
                new ProviderResponse.ProviderError("provider_error", "401 Unauthorized", 401, false));
        var forbidden = new FakeProvider().answering(request ->
                new ProviderResponse.ProviderError("provider_error", "403 Forbidden", 403, false));

        assertThat(verify(unauthorized, LiveCheck.ERROR).detail())
                .startsWith("the credentials were refused before the model was looked at");
        assertThat(verify(forbidden, LiveCheck.ERROR).status()).isEqualTo(FAIL);
    }

    @Test
    void a_provider_error_without_a_code_or_a_message_fails_the_error_check() {
        var noMessage = new FakeProvider().answering(request -> new ProviderResponse.ProviderError("provider_error", " ", 404, false));
        var noCode = new FakeProvider().answering(request -> new ProviderResponse.ProviderError(null, "404 Not Found", 404, false));

        assertThat(verify(noMessage, LiveCheck.ERROR).status()).isEqualTo(FAIL);
        assertThat(verify(noCode, LiveCheck.ERROR).status()).isEqualTo(FAIL);
    }

    @Test
    void a_stream_the_provider_rejects_fails_the_check_with_its_code_status_and_message() {
        var fake = new FakeProvider().streamFailingWith(
                new com.aether.gateway.core.domain.ProviderStreamException(401, "invalid_api_key", "The key was rejected", false));

        LiveResult result = verify(fake, LiveCheck.STREAMING);

        assertThat(result.status()).isEqualTo(FAIL);
        assertThat(result.detail()).isEqualTo("provider error invalid_api_key (HTTP 401): The key was rejected");
    }

    @Test
    void a_batch_the_provider_rejects_fails_the_check_with_its_status_and_message() {
        var fake = new FakeProvider().withBatchApi().batchFailingWith(
                new com.aether.gateway.core.domain.batch.BatchProviderException(403, "Batch API is not enabled for this key"));
        var suite = suiteFor(fake, configuredWith("AETHER_LIVE_BATCH", "1"));

        LiveResult result = suite.verify(suite.providers().getFirst(), LiveCheck.BATCH);

        assertThat(result.status()).isEqualTo(FAIL);
        assertThat(result.detail()).isEqualTo("batch error (HTTP 403): Batch API is not enabled for this key");
    }

    @Test
    void a_secret_in_a_provider_error_never_reaches_the_result() {
        var fake = new FakeProvider().answering(request -> new ProviderResponse.ProviderError(
                "invalid_api_key", "Incorrect API key provided: " + FakeProvider.API_KEY, 401, false));

        LiveResult result = verify(fake, LiveCheck.CHAT);

        assertThat(result.status()).isEqualTo(FAIL);
        assertThat(result.detail()).doesNotContain(FakeProvider.API_KEY).contains("Incorrect API key provided: ***");
    }

    @Test
    void a_secret_in_an_exception_thrown_by_the_adapter_never_reaches_the_result() {
        var fake = new FakeProvider().answering(request -> {
            throw new IllegalStateException("GET https://provider.example/v1?key=" + FakeProvider.API_KEY + " timed out");
        });

        LiveResult result = verify(fake, LiveCheck.USAGE);

        assertThat(result.status()).isEqualTo(FAIL);
        assertThat(result.detail()).doesNotContain(FakeProvider.API_KEY).contains("timed out");
    }

    @Test
    void credentials_the_adapter_cannot_be_built_from_fail_the_check_instead_of_crashing_the_run() {
        var broken = new LiveProvider("fake", List.of(FakeProvider.API_KEY_ENV), List.of(FakeProvider.API_KEY_ENV), "fake-model", false, null, true, true,
                (env, http) -> {
                    throw new IllegalArgumentException("Service account private_key is not a PKCS#8 RSA key");
                });
        var suite = new LiveSuite(LiveEnv.of(FakeProvider.CONFIGURED), List.of(broken));

        LiveResult result = suite.verify(broken, LiveCheck.CHAT);

        assertThat(result.status()).isEqualTo(FAIL);
        assertThat(result.detail()).contains("not a PKCS#8 RSA key");
    }

    @Test
    void once_the_request_ceiling_is_reached_no_further_request_is_sent_and_the_remaining_checks_fail() {
        var fake = new FakeProvider();
        var suite = suiteFor(fake, configuredWith("AETHER_LIVE_MAX_REQUESTS", "2"));
        LiveProvider provider = suite.providers().getFirst();

        List<LiveResult> results = List.of(
                suite.verify(provider, LiveCheck.CHAT), suite.verify(provider, LiveCheck.STREAMING),
                suite.verify(provider, LiveCheck.TOOL_CALL), suite.verify(provider, LiveCheck.USAGE));

        assertThat(results).extracting(LiveResult::status).containsExactly(PASS, PASS, FAIL, FAIL);
        assertThat(results.get(2).detail())
                .isEqualTo("spend ceiling of 2 request(s) per run reached; raise AETHER_LIVE_MAX_REQUESTS to send more");
        assertThat(fake.chatRequests()).hasSize(2);
        assertThat(suite.requestsSent()).isEqualTo(2);
    }

    @Test
    void a_check_that_runs_out_of_requests_half_way_fails_with_the_ceiling_as_its_reason() {
        var fake = new FakeProvider().withBatchApi();
        var env = configuredWith("AETHER_LIVE_BATCH", "1");
        env.put("AETHER_LIVE_MAX_REQUESTS", "2");
        var suite = new LiveSuite(LiveEnv.of(env), List.of(fake.provider()));

        LiveResult result = suite.verify(suite.providers().getFirst(), LiveCheck.BATCH);

        assertThat(result.status()).isEqualTo(FAIL);
        assertThat(result.detail()).startsWith("spend ceiling of 2 request(s) per run reached");
        assertThat(fake.batchCalls()).containsExactly("create", "retrieve");
    }

    @Test
    void an_empty_reply_fails_the_chat_check_unless_the_model_ran_out_of_its_token_allowance() {
        var silent = new FakeProvider().answering(request ->
                FakeProvider.completion(new ChatMessage("assistant", ""), "stop", Usage.of(9, 0)));
        var truncated = new FakeProvider().answering(request ->
                FakeProvider.completion(new ChatMessage("assistant", ""), "length", Usage.of(9, 64)));

        assertThat(verify(silent, LiveCheck.CHAT).status()).isEqualTo(FAIL);
        assertThat(verify(truncated, LiveCheck.CHAT).status()).isEqualTo(PASS);
    }

    @Test
    void a_reply_without_the_forced_tool_call_fails_the_tool_call_check() {
        var fake = new FakeProvider().answering(request ->
                FakeProvider.completion(new ChatMessage("assistant", "It is sunny."), "stop", Usage.of(9, 4)));

        LiveResult result = verify(fake, LiveCheck.TOOL_CALL);

        assertThat(result.status()).isEqualTo(FAIL);
        assertThat(result.detail()).contains("tool call");
    }

    @Test
    void tool_call_arguments_that_are_not_a_json_object_fail_the_tool_call_check() {
        var fake = new FakeProvider().answering(request -> FakeProvider.completion(
                new ChatMessage("assistant", "", List.of(new ToolCall("call_1", "function", "get_weather", "{\"city\":")), null),
                "tool_calls", Usage.of(9, 4)));

        assertThat(verify(fake, LiveCheck.TOOL_CALL).status()).isEqualTo(FAIL);
    }

    @Test
    void a_stream_that_never_ends_with_a_last_chunk_fails_the_streaming_check() {
        var fake = new FakeProvider().streaming(List.of(new ProviderResponse.StreamChunk("s1", 0, "po", false)));

        LiveResult result = verify(fake, LiveCheck.STREAMING);

        assertThat(result.status()).isEqualTo(FAIL);
        assertThat(result.detail()).contains("last chunk");
    }

    @Test
    void a_stream_with_no_text_fails_the_streaming_check() {
        var fake = new FakeProvider().streaming(List.of(new ProviderResponse.StreamChunk("s1", 0, "", true)));

        assertThat(verify(fake, LiveCheck.STREAMING).status()).isEqualTo(FAIL);
    }

    @Test
    void usage_that_does_not_add_up_fails_the_usage_check() {
        var noPromptTokens = new FakeProvider().answering(request ->
                FakeProvider.completion(new ChatMessage("assistant", "pong"), "stop", Usage.of(0, 3)));
        var moreCachedThanSent = new FakeProvider().answering(request ->
                FakeProvider.completion(new ChatMessage("assistant", "pong"), "stop", new Usage(9, 3, 12, 0, 40)));
        var totalBelowParts = new FakeProvider().answering(request ->
                FakeProvider.completion(new ChatMessage("assistant", "pong"), "stop", new Usage(9, 3, 5)));

        assertThat(verify(noPromptTokens, LiveCheck.USAGE).status()).isEqualTo(FAIL);
        assertThat(verify(moreCachedThanSent, LiveCheck.USAGE).status()).isEqualTo(FAIL);
        assertThat(verify(totalBelowParts, LiveCheck.USAGE).status()).isEqualTo(FAIL);
    }

    @Test
    void more_output_tokens_than_the_cap_allows_fails_the_usage_check() {
        var fake = new FakeProvider().answering(request ->
                FakeProvider.completion(new ChatMessage("assistant", "pong"), "stop", Usage.of(9, 500)));

        LiveResult result = verify(fake, LiveCheck.USAGE);

        assertThat(result.status()).isEqualTo(FAIL);
        assertThat(result.detail()).contains("max_tokens");
    }

    @Test
    void prompt_cache_counts_within_the_prompt_pass_the_usage_check() {
        var fake = new FakeProvider().answering(request ->
                FakeProvider.completion(new ChatMessage("assistant", "pong"), "stop", Usage.withCache(4, 3, 2, 3)));

        assertThat(verify(fake, LiveCheck.USAGE).status()).isEqualTo(PASS);
    }

    @Test
    void an_embeddings_failure_or_an_empty_vector_fails_the_embeddings_check() {
        var refused = new FakeProvider().embedding(request -> new EmbeddingOutcome.Failure(
                new ProviderResponse.ProviderError("model_not_found", "no such embedding model", 404, false)));
        var empty = new FakeProvider().embedding(request -> new EmbeddingOutcome.Success(
                new com.aether.gateway.core.domain.EmbeddingResponse(
                        request.model(), List.of(new com.aether.gateway.core.domain.Embedding(0, List.of())), 1)));

        assertThat(verify(refused, LiveCheck.EMBEDDINGS).detail()).contains("no such embedding model");
        assertThat(verify(empty, LiveCheck.EMBEDDINGS).status()).isEqualTo(FAIL);
    }

    @Test
    void runs_only_the_providers_named_in_the_environment() {
        assertThat(LiveSuite.live(Map.of("AETHER_LIVE_PROVIDERS", "openai, groq")).providers())
                .extracting(LiveProvider::id).containsExactly("openai", "groq");
    }

    @Test
    void runs_every_provider_when_none_or_all_is_named() {
        assertThat(LiveSuite.live(Map.of()).providers()).isEqualTo(LiveProviders.all());
        assertThat(LiveSuite.live(Map.of("AETHER_LIVE_PROVIDERS", "all")).providers()).isEqualTo(LiveProviders.all());
        assertThat(LiveSuite.live(Map.of("AETHER_LIVE_PROVIDERS", " ")).providers()).isEqualTo(LiveProviders.all());
    }

    @Test
    void refuses_a_provider_selection_it_does_not_know_rather_than_running_nothing() {
        assertThatThrownBy(() -> LiveSuite.live(Map.of("AETHER_LIVE_PROVIDERS", "openai,opnai")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("opnai");
    }

    @Test
    void reports_one_tab_separated_line_per_check_with_the_detail_on_a_single_line() {
        var fake = new FakeProvider().answering(request ->
                new ProviderResponse.ProviderError("bad_request", "first line\nsecond\tline", 400, false));
        var suite = suiteFor(fake, FakeProvider.CONFIGURED);
        LiveProvider provider = suite.providers().getFirst();
        suite.verify(provider, LiveCheck.STREAMING);
        suite.verify(provider, LiveCheck.CHAT);
        suite.verify(provider, LiveCheck.BATCH);

        assertThat(suite.report().lines()).hasSize(3);
        assertThat(suite.report().lines().toList().get(0)).isEqualTo("fake\tstreaming\tpass\t");
        assertThat(suite.report().lines().toList().get(1))
                .startsWith("fake\tchat\tfail\t").contains("first line second line");
        assertThat(suite.report().lines().toList().get(2)).isEqualTo("fake\tbatch\tskipped\topt-in: set AETHER_LIVE_BATCH=1");
    }

    @Test
    void the_report_carries_no_secret_even_when_every_check_failed_on_one() {
        var fake = new FakeProvider()
                .answering(request -> new ProviderResponse.ProviderError("unauthorized", "bad key " + FakeProvider.API_KEY, 401, false))
                .streaming(List.of())
                .embedding(request -> new EmbeddingOutcome.Failure(
                        new ProviderResponse.ProviderError("unauthorized", "bad key " + FakeProvider.API_KEY, 401, false)));
        var suite = suiteFor(fake, FakeProvider.CONFIGURED);

        Arrays.stream(LiveCheck.values()).forEach(check -> suite.verify(suite.providers().getFirst(), check));

        assertThat(suite.report()).doesNotContain(FakeProvider.API_KEY).contains("fail");
    }
}
