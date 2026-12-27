package com.aether.gateway.live;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.batch.BatchProviderException;
import com.aether.gateway.core.domain.batch.BatchRequest;
import com.aether.gateway.core.domain.batch.BatchSubmission;
import com.aether.gateway.core.domain.batch.ProviderBatch;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.ProviderAdapter;
import reactor.adapter.JdkFlowAdapter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The checks themselves. Each one sends a single tiny request through the
 * provider's real adapter (the batch smoke needs three or four: upload,
 * create, read back, cancel) and throws an {@link AssertionError} saying
 * what was wrong with the answer. The error check is the one that wants a
 * refusal: it asks for a model that does not exist.
 */
final class LiveChecks {

    /** The most any one request may generate, so a run costs fractions of a cent whatever the model. */
    static final int MAX_OUTPUT_TOKENS = 64;

    /** A model name no provider serves, so asking for it shows how the adapter reports a refusal. */
    static final String UNKNOWN_MODEL = "aether-live-no-such-model";

    private static final Duration STREAM_TIMEOUT = Duration.ofSeconds(90);
    private static final String PROMPT = "Reply with exactly one word: pong";
    private static final String TOOL_PROMPT = "What is the weather in Paris? Use the get_weather tool.";
    private static final String WEATHER_TOOL = """
            {"type":"function","function":{"name":"get_weather","description":"Current weather for a city","parameters":{"type":"object","properties":{"city":{"type":"string"}},"required":["city"]}}}""";
    private static final String FORCED = "\"required\"";
    private static final String BATCH_ENDPOINT = "/v1/chat/completions";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private LiveChecks() {
    }

    /** Why this check does not apply to this provider as configured, or empty when it should run. */
    static Optional<String> skipReason(LiveCheck check, LiveProvider provider, LiveTarget.Ready target, boolean batchOptedIn) {
        return switch (check) {
            case EMBEDDINGS -> !provider.embeddings()
                    ? Optional.of("no embeddings API")
                    : target.embeddingModel().isPresent()
                            ? Optional.empty()
                            : Optional.of("no default embedding model: set " + provider.embeddingModelEnv());
            case BATCH -> !batchOptedIn
                    ? Optional.of("opt-in: set " + LiveSuite.BATCH_SETTING + "=1")
                    : target.adapter().batches().isPresent() ? Optional.empty() : Optional.of("no batch API as configured");
            case CHAT, STREAMING, TOOL_CALL, ERROR, USAGE -> Optional.empty();
        };
    }

    static void run(LiveCheck check, LiveProvider provider, LiveTarget.Ready target) {
        switch (check) {
            case CHAT -> chat(target.adapter(), target.model());
            case STREAMING -> streaming(target.adapter(), target.model());
            case TOOL_CALL -> toolCall(target.adapter(), target.model(), provider.forcedToolChoice());
            case ERROR -> error(target.adapter());
            case EMBEDDINGS -> embeddings(target.adapter(), target.embeddingModel().orElseThrow());
            case USAGE -> usage(target.adapter(), target.model());
            case BATCH -> batch(target.adapter(), target.model());
        }
    }

    private static void chat(ProviderAdapter adapter, String model) {
        ChatCompletionChoice choice = firstChoice(completion(adapter.invoke(request(model, false, PROMPT, List.of(), null))));
        require(!choice.message().content().isBlank() || ranOutOfTokens(choice.finishReason()),
                "the reply has no text (finish_reason " + choice.finishReason() + ")");
    }

    private static void streaming(ProviderAdapter adapter, String model) {
        List<ProviderResponse.StreamChunk> chunks = JdkFlowAdapter
                .flowPublisherToFlux(adapter.invokeStreaming(request(model, true, PROMPT, List.of(), null)))
                .collectList()
                .block(STREAM_TIMEOUT);
        require(chunks != null && !chunks.isEmpty(), "the stream produced no chunks");
        require(chunks.getLast().last(), "the stream did not end with a last chunk");
        String text = chunks.stream().map(ProviderResponse.StreamChunk::deltaContent).filter(delta -> delta != null).collect(Collectors.joining());
        boolean truncated = chunks.stream().anyMatch(chunk -> ranOutOfTokens(chunk.finishReason()));
        require(!text.isBlank() || truncated, "the stream carried no text");
    }

    /**
     * The tool is forced wherever the provider can be made to call one.
     * Where it cannot (the adapter refuses a forced choice with a 400),
     * the prompt asks for the tool by name and the model has to pick it.
     */
    private static void toolCall(ProviderAdapter adapter, String model, boolean forced) {
        ChatCompletionChoice choice = firstChoice(completion(
                adapter.invoke(request(model, false, TOOL_PROMPT, List.of(WEATHER_TOOL), forced ? FORCED : null))));
        List<ToolCall> calls = choice.message().toolCalls();
        require(!calls.isEmpty(), (forced
                ? "the reply carries no tool call although one was forced"
                : "the reply carries no tool call although the prompt asked for one; this provider cannot force a tool choice")
                + " (finish_reason " + choice.finishReason() + ")");
        require("get_weather".equals(calls.getFirst().functionName()),
                "the tool call names '" + calls.getFirst().functionName() + "', not get_weather");
        require(isJsonObject(calls.getFirst().argumentsJson()), "the tool call arguments are not a JSON object");
    }

    /**
     * The error path: a model that does not exist must come back as a
     * {@link ProviderResponse.ProviderError} with the provider's 4xx
     * status, not marked retryable (the router would otherwise walk the
     * failover chain for a request no provider can serve). An exception
     * out of the adapter fails the check like any other.
     */
    private static void error(ProviderAdapter adapter) {
        ProviderResponse response = adapter.invoke(request(UNKNOWN_MODEL, false, PROMPT, List.of(), null));
        if (!(response instanceof ProviderResponse.ProviderError refusal)) {
            throw new AssertionError("the provider answered a request for a model that does not exist (" + UNKNOWN_MODEL + ")");
        }
        int status = refusal.httpStatus();
        require(status != 401 && status != 403, "the credentials were refused before the model was looked at: " + describe(refusal));
        require(status >= 400 && status < 500, "an unknown model should be refused with a 4xx client error, got " + describe(refusal));
        require(!refusal.retryable(),
                "an unknown model was refused with a retryable error, which would send the request down the failover chain: " + describe(refusal));
        require(isPresent(refusal.errorCode()) && isPresent(refusal.message()), "the provider error has no code or no message: " + describe(refusal));
    }

    private static void embeddings(ProviderAdapter adapter, String model) {
        EmbeddingOutcome outcome = adapter.embed(new EmbeddingRequest(model, List.of("aether live verification"), null));
        if (outcome instanceof EmbeddingOutcome.Failure failure) {
            throw new AssertionError(describe(failure.error()));
        }
        var data = ((EmbeddingOutcome.Success) outcome).response().data();
        require(data.size() == 1, "one input should give one embedding, got " + data.size());
        require(!data.getFirst().vector().isEmpty(), "the embedding vector is empty");
    }

    /**
     * Sanity of the token counts cost reporting is built on, prompt-cache
     * fields included. Nothing here needs a cache hit: a prompt this small
     * is never cached, so the cache counts only have to be consistent.
     */
    private static void usage(ProviderAdapter adapter, String model) {
        Usage usage = completion(adapter.invoke(request(model, false, PROMPT, List.of(), null))).usage();
        require(usage != null, "the reply carries no usage");
        require(usage.promptTokens() > 0, "prompt_tokens is " + usage.promptTokens());
        require(usage.completionTokens() > 0, "completion_tokens is " + usage.completionTokens());
        require(usage.completionTokens() <= MAX_OUTPUT_TOKENS,
                "completion_tokens is " + usage.completionTokens() + " although max_tokens was " + MAX_OUTPUT_TOKENS);
        require(usage.totalTokens() >= usage.promptTokens() + usage.completionTokens(),
                "total_tokens " + usage.totalTokens() + " is less than prompt " + usage.promptTokens()
                        + " + completion " + usage.completionTokens());
        require(usage.cacheReadTokens() >= 0 && usage.cacheWriteTokens() >= 0,
                "a prompt-cache token count is negative (read " + usage.cacheReadTokens() + ", write " + usage.cacheWriteTokens() + ")");
        require(usage.uncachedInputTokens() >= 0,
                "prompt-cache tokens (read " + usage.cacheReadTokens() + ", write " + usage.cacheWriteTokens()
                        + ") exceed prompt_tokens " + usage.promptTokens());
    }

    /**
     * Proves the provider accepts a one-line batch and reports it back,
     * then cancels it: waiting for a batch to finish can take hours, and
     * a cancelled batch costs nothing.
     */
    private static void batch(ProviderAdapter adapter, String model) {
        BatchCapability batches = adapter.batches().orElseThrow();
        var line = new BatchRequest("aether-live-verification", request(model, false, PROMPT, List.of(), null));
        BatchSubmission submission = batches.storesInput()
                ? BatchSubmission.ofFile(batches.uploadInput(openAiBatchLine(line).getBytes(StandardCharsets.UTF_8)))
                : BatchSubmission.ofRequests(List.of(line));
        ProviderBatch created = batches.create(submission, BATCH_ENDPOINT, "24h");
        require(created.id() != null && !created.id().isBlank(), "the provider returned no batch id");
        ProviderBatch seen = batches.retrieve(created.id());
        require(created.id().equals(seen.id()), "asked for batch " + created.id() + " but was given " + seen.id());
        require(seen.status() != null && !seen.status().isBlank(), "the batch has no status");
        cancelIfStillRunning(batches, created.id());
    }

    private static void cancelIfStillRunning(BatchCapability batches, String batchId) {
        try {
            batches.cancel(batchId);
        } catch (BatchProviderException alreadyFinished) {
            // A one-line batch can finish before the cancel arrives; there is then nothing left to stop.
        }
    }

    private static String openAiBatchLine(BatchRequest line) {
        ObjectNode root = JSON.createObjectNode();
        root.put("custom_id", line.customId());
        root.put("method", "POST");
        root.put("url", BATCH_ENDPOINT);
        ObjectNode body = root.putObject("body");
        body.put("model", line.request().model());
        body.put("max_completion_tokens", line.request().options().maxTokens());
        ObjectNode message = body.putArray("messages").addObject();
        message.put("role", "user");
        message.put("content", line.request().messages().getFirst().content());
        return JSON.writeValueAsString(root) + "\n";
    }

    private static ChatCompletionRequest request(String model, boolean stream, String prompt, List<String> tools, String toolChoice) {
        return new ChatCompletionRequest(model, List.of(new ChatMessage("user", prompt)), stream, null, tools, toolChoice, null,
                new GenerationOptions(MAX_OUTPUT_TOKENS, List.of(), null, null, null));
    }

    private static ChatCompletionResponse completion(ProviderResponse response) {
        return switch (response) {
            case ProviderResponse.Completion completion -> completion.response();
            case ProviderResponse.ProviderError error -> throw new AssertionError(describe(error));
            case ProviderResponse.StreamChunk chunk -> throw new AssertionError("a stream chunk was returned for a non-streaming request");
        };
    }

    private static ChatCompletionChoice firstChoice(ChatCompletionResponse response) {
        require(!response.choices().isEmpty(), "the reply has no choices");
        return response.choices().getFirst();
    }

    private static String describe(ProviderResponse.ProviderError error) {
        return "provider error " + error.errorCode() + " (HTTP " + error.httpStatus() + "): " + error.message();
    }

    private static boolean isPresent(String text) {
        return text != null && !text.isBlank();
    }

    private static boolean ranOutOfTokens(String finishReason) {
        return "length".equals(finishReason);
    }

    private static boolean isJsonObject(String text) {
        try {
            return JSON.readTree(text).isObject();
        } catch (JacksonException e) {
            return false;
        }
    }

    private static void require(boolean condition, String problem) {
        if (!condition) {
            throw new AssertionError(problem);
        }
    }
}
