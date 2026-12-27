package com.aether.gateway.providers.gemini;

import com.aether.gateway.providers.UpstreamHttp;
import com.aether.gateway.core.domain.batch.BatchCounts;
import com.aether.gateway.core.domain.batch.BatchOutcome;
import com.aether.gateway.core.domain.batch.BatchProviderException;
import com.aether.gateway.core.domain.batch.BatchRequest;
import com.aether.gateway.core.domain.batch.BatchResults;
import com.aether.gateway.core.domain.batch.BatchSubmission;
import com.aether.gateway.core.domain.batch.ProviderBatch;
import com.aether.gateway.core.port.BatchCapability;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.StreamSupport;

/**
 * Issue #26: the Gemini API's batch mode. The batch's requests are sent
 * inline to {@code models/{model}:batchGenerateContent}, each keyed by its
 * {@code custom_id}; results come back inline, or as a responses file for
 * large batches, and are translated back one outcome per line.
 */
class GeminiBatchClient implements BatchCapability {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final String providerName;
    private final String apiKey;
    private final RestClient restClient;

    GeminiBatchClient(String providerName, String baseUrl, String apiKey, RestClient.Builder restBuilder) {
        this.providerName = providerName;
        this.apiKey = apiKey;
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.restClient = UpstreamHttp.forBatchTransfers(restBuilder).baseUrl(base).build();
    }

    @Override
    public boolean storesInput() {
        return false;
    }

    @Override
    public ProviderBatch create(BatchSubmission submission, String endpoint, String completionWindow) {
        List<BatchRequest> requests = submission.requests();
        if (requests.isEmpty()) {
            throw new BatchProviderException(400, "A batch needs at least one request");
        }
        String model = requests.getFirst().request().model();
        ObjectNode body = JSON.createObjectNode();
        ObjectNode batch = body.putObject("batch");
        batch.put("display_name", "aether-batch");
        ArrayNode lines = batch.putObject("input_config").putObject("requests").putArray("requests");
        requests.forEach(line -> {
            ObjectNode entry = lines.addObject();
            entry.set("request", GeminiBatchTranslation.request(line.request()));
            entry.putObject("metadata").put("key", line.customId());
        });
        return toBatch(call(() -> restClient.post()
                .uri(withKey(builder -> builder.path("/v1beta/models/{model}:batchGenerateContent").build(model)))
                .contentType(MediaType.APPLICATION_JSON)
                .body(JSON.writeValueAsString(body))
                .retrieve()
                .body(String.class)));
    }

    @Override
    public ProviderBatch retrieve(String providerBatchId) {
        return toBatch(get(providerBatchId));
    }

    @Override
    public ProviderBatch cancel(String providerBatchId) {
        call(() -> restClient.post()
                .uri(withKey(builder -> builder.path("/v1beta/" + providerBatchId + ":cancel").build()))
                .retrieve()
                .body(String.class));
        return retrieve(providerBatchId);
    }

    @Override
    public BatchResults results(String providerOutputFileId) {
        JsonNode operation = get(providerOutputFileId);
        JsonNode batch = batchOf(operation);
        JsonNode output = operation.path("response").isObject() ? operation.path("response") : batch.path("output");
        String model = batch.path("model").asString("").replaceFirst("^models/", "");
        JsonNode inlined = output.path("inlinedResponses").path("inlinedResponses");
        if (inlined.isArray()) {
            return BatchResults.of(StreamSupport.stream(inlined.spliterator(), false)
                    .map(entry -> outcome(model, entry.path("metadata").path("key").asString(""), entry))
                    .toList());
        }
        String file = output.path("responsesFile").asString("");
        if (file.isBlank()) {
            return BatchResults.of(List.of());
        }
        byte[] content = request(() -> restClient.get()
                .uri(withKey(builder -> builder.path("/download/v1beta/" + file + ":download").queryParam("alt", "media").build()))
                .retrieve()
                .body(byte[].class));
        String text = content == null ? "" : new String(content, StandardCharsets.UTF_8);
        return BatchResults.of(text.lines()
                .filter(line -> !line.isBlank())
                .map(JSON::readTree)
                .map(line -> outcome(model, line.path("key").asString(""), line))
                .toList());
    }

    private BatchOutcome outcome(String model, String customId, JsonNode entry) {
        return entry.path("response").isObject()
                ? GeminiBatchTranslation.outcome(providerName, model, customId, entry.path("response"))
                : GeminiBatchTranslation.error(customId, entry.path("error"));
    }

    private JsonNode get(String providerBatchId) {
        return call(() -> restClient.get()
                .uri(withKey(builder -> builder.path("/v1beta/" + providerBatchId).build()))
                .retrieve()
                .body(String.class));
    }

    private static JsonNode batchOf(JsonNode operation) {
        return operation.path("metadata").isObject() ? operation.path("metadata") : operation;
    }

    private static ProviderBatch toBatch(JsonNode operation) {
        JsonNode batch = batchOf(operation);
        String name = operation.path("name").asString(batch.path("name").asString(""));
        String status = GeminiBatchTranslation.status(batch.path("state").asString(""));
        JsonNode stats = batch.path("batchStats");
        long total = stats.path("requestCount").asLong(0);
        long succeeded = stats.path("successfulRequestCount").asLong(0);
        long failed = stats.path("failedRequestCount").asLong(0);
        return new ProviderBatch(name, status, "completed".equals(status) ? name : null,
                new BatchCounts((int) total, (int) succeeded, (int) failed));
    }

    private Function<UriBuilder, URI> withKey(Function<UriBuilder, URI> uri) {
        return builder -> {
            URI built = uri.apply(builder);
            return Optional.ofNullable(apiKey).filter(key -> !key.isBlank())
                    .map(key -> org.springframework.web.util.UriComponentsBuilder.fromUri(built).queryParam("key", key).build(true).toUri())
                    .orElse(built);
        };
    }

    private JsonNode call(Supplier<String> body) {
        String text = request(body);
        return JSON.readTree(text == null || text.isBlank() ? "{}" : text);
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
