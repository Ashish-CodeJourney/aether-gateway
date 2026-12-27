package com.aether.gateway.providers.openai;

import com.aether.gateway.providers.UpstreamHttp;
import com.aether.gateway.core.domain.batch.BatchCounts;
import com.aether.gateway.core.domain.batch.BatchProviderException;
import com.aether.gateway.core.domain.batch.BatchResults;
import com.aether.gateway.core.domain.batch.ProviderBatch;
import com.aether.gateway.core.port.BatchCapability;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Issue #26: OpenAI's batch API ({@code /files} and {@code /batches}),
 * spoken by OpenAI itself and by OpenAI-compatible providers that offer
 * it. Batch input and output are already in OpenAI's format, so nothing
 * is translated; results are only read to sum their token usage.
 */
public class OpenAiBatchClient implements BatchCapability {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final String providerName;
    private final RestClient restClient;

    public OpenAiBatchClient(String providerName, String baseUrl, String apiKey, RestClient.Builder restBuilder) {
        this.providerName = providerName;
        RestClient.Builder builder = UpstreamHttp.forBatchTransfers(restBuilder).baseUrl(baseUrl);
        if (apiKey != null && !apiKey.isBlank()) {
            builder = builder.defaultHeader("Authorization", "Bearer " + apiKey);
        }
        this.restClient = builder.build();
    }

    @Override
    public String uploadInput(byte[] jsonl) {
        var parts = new LinkedMultiValueMap<String, Object>();
        parts.add("purpose", "batch");
        parts.add("file", new ByteArrayResource(jsonl) {
            @Override
            public String getFilename() {
                return "batch-input.jsonl";
            }
        });
        JsonNode file = call(() -> restClient.post().uri("/files")
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(parts)
                .retrieve()
                .body(String.class));
        return file.path("id").asString();
    }

    @Override
    public ProviderBatch create(com.aether.gateway.core.domain.batch.BatchSubmission submission, String endpoint, String completionWindow) {
        String providerInputFileId = submission.providerInputFileId();
        Map<String, String> body = Map.of(
                "input_file_id", providerInputFileId, "endpoint", endpoint, "completion_window", completionWindow);
        return toBatch(call(() -> restClient.post().uri("/batches")
                .contentType(MediaType.APPLICATION_JSON)
                .body(JSON.writeValueAsString(body))
                .retrieve()
                .body(String.class)));
    }

    @Override
    public ProviderBatch retrieve(String providerBatchId) {
        return toBatch(call(() -> restClient.get().uri("/batches/{id}", providerBatchId).retrieve().body(String.class)));
    }

    @Override
    public ProviderBatch cancel(String providerBatchId) {
        return toBatch(call(() -> restClient.post().uri("/batches/{id}/cancel", providerBatchId).retrieve().body(String.class)));
    }

    @Override
    public BatchResults results(String providerOutputFileId) {
        byte[] content = request(() -> restClient.get().uri("/files/{id}/content", providerOutputFileId).retrieve().body(byte[].class));
        byte[] jsonl = content == null ? new byte[0] : content;
        long[] usage = new String(jsonl, StandardCharsets.UTF_8).lines()
                .filter(line -> !line.isBlank())
                .map(line -> JSON.readTree(line).path("response").path("body").path("usage"))
                .map(node -> new long[]{node.path("prompt_tokens").asLong(0), node.path("completion_tokens").asLong(0)})
                .reduce(new long[]{0, 0}, (a, b) -> new long[]{a[0] + b[0], a[1] + b[1]});
        return new BatchResults(jsonl, usage[0], usage[1]);
    }

    private static ProviderBatch toBatch(JsonNode node) {
        JsonNode counts = node.path("request_counts");
        JsonNode output = node.path("output_file_id");
        return new ProviderBatch(
                node.path("id").asString(),
                node.path("status").asString(),
                output.isString() ? output.asString() : null,
                new BatchCounts(counts.path("total").asInt(0), counts.path("completed").asInt(0), counts.path("failed").asInt(0)));
    }

    private JsonNode call(Supplier<String> body) {
        String text = request(body);
        return JSON.readTree(text == null ? "{}" : text);
    }

    private <T> T request(Supplier<T> call) {
        try {
            return call.get();
        } catch (HttpStatusCodeException e) {
            throw new BatchProviderException(e.getStatusCode().value(),
                    "Provider '" + providerName + "' refused the batch call: " + e.getStatusText());
        } catch (RestClientException e) {
            throw new BatchProviderException(502, "Provider '" + providerName + "' is unreachable");
        }
    }
}
