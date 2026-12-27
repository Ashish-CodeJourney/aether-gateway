package com.aether.gateway.providers.anthropic;

import com.aether.gateway.providers.UpstreamHttp;
import com.aether.gateway.core.domain.batch.BatchCounts;
import com.aether.gateway.core.domain.batch.BatchOutcome;
import com.aether.gateway.core.domain.batch.BatchProviderException;
import com.aether.gateway.core.domain.batch.BatchResults;
import com.aether.gateway.core.domain.batch.BatchSubmission;
import com.aether.gateway.core.domain.batch.ProviderBatch;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicResponse;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Issue #26: Anthropic's Message Batches API ({@code /v1/messages/batches}).
 * Anthropic has no batch file API, so the gateway keeps the input and each
 * line is sent as a Messages request in the batch's {@code requests}.
 * Statuses map to OpenAI's names: {@code in_progress} stays in_progress,
 * {@code canceling} is cancelling, and {@code ended} is completed, or
 * cancelled when every request was canceled. An ended batch's output file
 * id is the batch id itself, since results are read from
 * {@code /messages/batches/{id}/results}.
 */
public class AnthropicBatchClient implements BatchCapability {

    private static final JsonMapper MAPPER = AnthropicMessages.mapper();

    private final String providerName;
    private final int defaultMaxTokens;
    private final int autoCacheSystemMinChars;
    private final RestClient restClient;

    AnthropicBatchClient(String providerName, int defaultMaxTokens, int autoCacheSystemMinChars, RestClient restClient) {
        this.providerName = providerName;
        this.defaultMaxTokens = defaultMaxTokens;
        this.autoCacheSystemMinChars = autoCacheSystemMinChars;
        this.restClient = UpstreamHttp.forBatchTransfers(restClient.mutate()).build();
    }

    @Override
    public boolean storesInput() {
        return false;
    }

    @Override
    public ProviderBatch create(BatchSubmission submission, String endpoint, String completionWindow) {
        List<Map<String, Object>> requests = submission.requests().stream()
                .map(line -> {
                    ObjectNode params = (ObjectNode) MAPPER.valueToTree(
                            AnthropicMessages.toWireRequest(line.request(), defaultMaxTokens, autoCacheSystemMinChars, false));
                    params.remove("stream");
                    return Map.<String, Object>of("custom_id", line.customId(), "params", params);
                })
                .toList();
        String body = MAPPER.writeValueAsString(Map.of("requests", requests));
        return toBatch(call(() -> restClient.post().uri("/messages/batches")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class)));
    }

    @Override
    public ProviderBatch retrieve(String providerBatchId) {
        return toBatch(call(() -> restClient.get().uri("/messages/batches/{id}", providerBatchId).retrieve().body(String.class)));
    }

    @Override
    public ProviderBatch cancel(String providerBatchId) {
        return toBatch(call(() -> restClient.post().uri("/messages/batches/{id}/cancel", providerBatchId).retrieve().body(String.class)));
    }

    @Override
    public BatchResults results(String providerOutputFileId) {
        String text = request(() -> restClient.get().uri("/messages/batches/{id}/results", providerOutputFileId)
                .retrieve().body(String.class));
        List<BatchOutcome> outcomes = (text == null ? "" : text).lines()
                .filter(line -> !line.isBlank())
                .map(line -> toOutcome(MAPPER.readTree(line)))
                .toList();
        return BatchResults.of(outcomes);
    }

    private static BatchOutcome toOutcome(JsonNode line) {
        String customId = line.path("custom_id").asString();
        JsonNode result = line.path("result");
        String type = result.path("type").asString("");
        if ("succeeded".equals(type)) {
            WireAnthropicResponse message = MAPPER.treeToValue(result.path("message"), WireAnthropicResponse.class);
            return BatchOutcome.succeeded(customId, AnthropicMessages.toDomainResponse(message));
        }
        if ("errored".equals(type)) {
            JsonNode error = result.path("error").path("error");
            return BatchOutcome.failed(customId, 400, error.path("type").asString("errored"), error.path("message").asString(""));
        }
        return BatchOutcome.failed(customId, 400, type, "The request was " + type + " before it ran");
    }

    private static ProviderBatch toBatch(JsonNode node) {
        JsonNode counts = node.path("request_counts");
        int processing = counts.path("processing").asInt(0);
        int succeeded = counts.path("succeeded").asInt(0);
        int errored = counts.path("errored").asInt(0);
        int canceled = counts.path("canceled").asInt(0);
        int expired = counts.path("expired").asInt(0);
        String id = node.path("id").asString();
        String status = switch (node.path("processing_status").asString("")) {
            case "canceling" -> "cancelling";
            case "ended" -> canceled > 0 && succeeded + errored + expired == 0 ? "cancelled" : "completed";
            default -> "in_progress";
        };
        boolean ended = "ended".equals(node.path("processing_status").asString(""));
        return new ProviderBatch(id, status, ended ? id : null,
                new BatchCounts(processing + succeeded + errored + canceled + expired, succeeded, errored + canceled + expired));
    }

    private JsonNode call(Supplier<String> body) {
        String text = request(body);
        return MAPPER.readTree(text == null ? "{}" : text);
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
