package com.aether.gateway.mockprovider.web;

import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.http.codec.multipart.Part;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Issue #26: an in-memory OpenAI batch API ({@code /v1/files},
 * {@code /v1/batches}). A batch completes the first time it is
 * retrieved; each input line gets a result with 10 prompt and 12
 * completion tokens, matching the chat endpoint's default usage.
 */
@RestController
public class MockBatchController {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int PROMPT_TOKENS = 10;
    private static final int COMPLETION_TOKENS = 12;

    private record Batch(String id, String inputFileId, String endpoint, String status, String outputFileId) {
    }

    private final Map<String, String> files = new ConcurrentHashMap<>();
    private final Map<String, Batch> batches = new ConcurrentHashMap<>();

    @PostMapping("/v1/files")
    public Mono<Map<String, Object>> upload(ServerWebExchange exchange) {
        return exchange.getMultipartData()
                .flatMap(parts -> {
                    Part file = parts.getFirst("file");
                    return file instanceof FilePart filePart
                            ? DataBufferUtils.join(filePart.content()).map(buffer -> buffer.toString(StandardCharsets.UTF_8))
                            : Mono.just("");
                })
                .map(content -> {
                    String id = "file-mock-" + UUID.randomUUID();
                    files.put(id, content);
                    return Map.of("id", id, "object", "file", "purpose", "batch", "bytes", content.length());
                });
    }

    @PostMapping("/v1/batches")
    public ResponseEntity<Map<String, Object>> create(@RequestBody Map<String, Object> request) {
        String inputFileId = String.valueOf(request.get("input_file_id"));
        if (!files.containsKey(inputFileId)) {
            return notFound("No such file: " + inputFileId);
        }
        var batch = new Batch("batch_mock_" + UUID.randomUUID(), inputFileId, String.valueOf(request.get("endpoint")),
                "validating", null);
        batches.put(batch.id(), batch);
        return ResponseEntity.ok(object(batch));
    }

    @GetMapping("/v1/batches/{id}")
    public ResponseEntity<Map<String, Object>> retrieve(@PathVariable("id") String id) {
        Batch batch = batches.computeIfPresent(id, (ignored, current) -> current.status().equals("validating")
                ? complete(current)
                : current);
        return batch == null ? notFound("No such batch: " + id) : ResponseEntity.ok(object(batch));
    }

    @PostMapping("/v1/batches/{id}/cancel")
    public ResponseEntity<Map<String, Object>> cancel(@PathVariable("id") String id) {
        Batch batch = batches.computeIfPresent(id, (ignored, current) ->
                new Batch(current.id(), current.inputFileId(), current.endpoint(), "cancelled", current.outputFileId()));
        return batch == null ? notFound("No such batch: " + id) : ResponseEntity.ok(object(batch));
    }

    @GetMapping(value = "/v1/files/{id}/content")
    public ResponseEntity<String> content(@PathVariable("id") String id) {
        String content = files.get(id);
        return content == null
                ? ResponseEntity.status(HttpStatus.NOT_FOUND).build()
                : ResponseEntity.ok().contentType(MediaType.parseMediaType("application/jsonl")).body(content);
    }

    private Batch complete(Batch batch) {
        String outputId = "file-mock-out-" + UUID.randomUUID();
        files.put(outputId, results(files.get(batch.inputFileId())));
        return new Batch(batch.id(), batch.inputFileId(), batch.endpoint(), "completed", outputId);
    }

    private static String results(String input) {
        StringBuilder output = new StringBuilder();
        inputLines(input).forEach(line -> {
            String model = line.path("body").path("model").asString("mock");
            Map<String, Object> body = Map.of(
                    "object", "chat.completion",
                    "model", model,
                    "choices", List.of(Map.of("index", 0, "finish_reason", "stop",
                            "message", Map.of("role", "assistant", "content", "mock batch reply"))),
                    "usage", Map.of("prompt_tokens", PROMPT_TOKENS, "completion_tokens", COMPLETION_TOKENS,
                            "total_tokens", PROMPT_TOKENS + COMPLETION_TOKENS));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", "batch_req_" + UUID.randomUUID());
            result.put("custom_id", line.path("custom_id").asString(""));
            result.put("response", Map.of("status_code", 200, "request_id", UUID.randomUUID().toString(), "body", body));
            result.put("error", null);
            output.append(JSON.writeValueAsString(result)).append('\n');
        });
        return output.toString();
    }

    private Map<String, Object> object(Batch batch) {
        int total = (int) inputLines(files.getOrDefault(batch.inputFileId(), "")).count();
        int completed = batch.status().equals("completed") ? total : 0;
        Map<String, Object> object = new LinkedHashMap<>();
        object.put("id", batch.id());
        object.put("object", "batch");
        object.put("endpoint", batch.endpoint());
        object.put("input_file_id", batch.inputFileId());
        object.put("completion_window", "24h");
        object.put("status", batch.status());
        object.put("output_file_id", batch.outputFileId());
        object.put("request_counts", Map.of("total", total, "completed", completed, "failed", 0));
        return object;
    }

    private static java.util.stream.Stream<JsonNode> inputLines(String input) {
        return input.lines().filter(line -> !line.isBlank()).map(JSON::readTree);
    }

    private static ResponseEntity<Map<String, Object>> notFound(String message) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", Map.of("message", message, "type", "invalid_request_error")));
    }
}
