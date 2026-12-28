package com.aether.gateway.providers.vertex;

import com.aether.gateway.providers.UpstreamHttp;
import com.aether.gateway.core.domain.batch.BatchCounts;
import com.aether.gateway.core.domain.batch.BatchOutcome;
import com.aether.gateway.core.domain.batch.BatchProviderException;
import com.aether.gateway.core.domain.batch.BatchRequest;
import com.aether.gateway.core.domain.batch.BatchResults;
import com.aether.gateway.core.domain.batch.BatchSubmission;
import com.aether.gateway.core.domain.batch.ProviderBatch;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.providers.anthropic.AnthropicMessages;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicResponse;
import com.aether.gateway.providers.gemini.GeminiBatchTranslation;
import com.aether.gateway.providers.gemini.GeminiParameters;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.StreamSupport;

/**
 * Vertex AI batch prediction. Batch input is translated to the
 * publisher's request format (Gemini's {@code GenerateContentRequest} or
 * Claude's Messages body), written as JSONL to the configured Cloud
 * Storage bucket, and a {@code batchPredictionJobs} job reads it from
 * there. Results are read from the prediction files the job writes to
 * its output directory in the same bucket.
 */
class VertexBatchClient implements BatchCapability {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PLATFORM_VERSION = "vertex-2023-10-16";
    private static final String PREFIX = "aether-batches/";

    private final VertexSettings settings;
    private final Supplier<String> accessToken;
    private final RestClient restClient;

    VertexBatchClient(VertexSettings settings, Supplier<String> accessToken, RestClient restClient) {
        this.settings = settings;
        this.accessToken = accessToken;
        this.restClient = UpstreamHttp.forBatchTransfers(restClient.mutate()).build();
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
        String folder = PREFIX + UUID.randomUUID();
        String inputObject = folder + "/input.jsonl";
        String jsonl = requests.stream()
                .map(this::instance)
                .map(JSON::writeValueAsString)
                .reduce(new StringBuilder(), (text, line) -> text.append(line).append('\n'), StringBuilder::append)
                .toString();
        String token = token();
        request(() -> restClient.post()
                .uri(URI.create(settings.storageBaseUrl() + "/upload/storage/v1/b/" + settings.batchBucket()
                        + "/o?uploadType=media&name=" + inputObject))
                .headers(headers -> headers.setBearerAuth(token))
                .contentType(MediaType.parseMediaType("application/jsonl"))
                .body(jsonl.getBytes(StandardCharsets.UTF_8))
                .retrieve()
                .body(String.class));
        ObjectNode job = JSON.createObjectNode();
        job.put("displayName", "aether-" + folder.substring(PREFIX.length()));
        job.put("model", "publishers/" + publisherSegment() + "/models/" + requests.getFirst().request().model());
        ObjectNode input = job.putObject("inputConfig");
        input.put("instancesFormat", "jsonl");
        input.putObject("gcsSource").putArray("uris").add(gcsUri(inputObject));
        ObjectNode output = job.putObject("outputConfig");
        output.put("predictionsFormat", "jsonl");
        output.putObject("gcsDestination").put("outputUriPrefix", gcsUri(folder + "/output"));
        ProviderBatch created = toBatch(call(() -> restClient.post()
                .uri(settings.apiUri(settings.locationPath() + "/batchPredictionJobs"))
                .headers(headers -> headers.setBearerAuth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .body(JSON.writeValueAsString(job))
                .retrieve()
                .body(String.class)));
        BatchCounts counts = created.counts().total() == 0 ? new BatchCounts(requests.size(), 0, 0) : created.counts();
        return new ProviderBatch(created.id(), created.status(), created.outputFileId(), counts);
    }

    @Override
    public ProviderBatch retrieve(String providerBatchId) {
        String token = token();
        return toBatch(call(() -> restClient.get()
                .uri(settings.apiUri(providerBatchId))
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve()
                .body(String.class)));
    }

    @Override
    public ProviderBatch cancel(String providerBatchId) {
        String token = token();
        call(() -> restClient.post()
                .uri(settings.apiUri(providerBatchId + ":cancel"))
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve()
                .body(String.class));
        return retrieve(providerBatchId);
    }

    @Override
    public BatchResults results(String providerOutputFileId) {
        String bucketPrefix = "gs://" + settings.batchBucket() + "/";
        if (!providerOutputFileId.startsWith(bucketPrefix)) {
            throw new BatchProviderException(502, "Batch output is outside bucket '" + settings.batchBucket() + "'");
        }
        String directory = providerOutputFileId.substring(bucketPrefix.length());
        String token = token();
        JsonNode listing = call(() -> restClient.get()
                .uri(URI.create(settings.storageBaseUrl() + "/storage/v1/b/" + settings.batchBucket() + "/o?prefix=" + directory + "/"))
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve()
                .body(String.class));
        List<BatchOutcome> outcomes = StreamSupport.stream(listing.path("items").spliterator(), false)
                .map(item -> item.path("name").asString(""))
                .filter(name -> name.endsWith(".jsonl") && name.substring(name.lastIndexOf('/') + 1).startsWith("predictions"))
                .flatMap(name -> download(name, token).lines())
                .filter(line -> !line.isBlank())
                .map(JSON::readTree)
                .map(this::outcome)
                .toList();
        return BatchResults.of(outcomes);
    }

    private String download(String objectName, String token) {
        byte[] content = request(() -> restClient.get()
                .uri(URI.create(settings.storageBaseUrl() + "/storage/v1/b/" + settings.batchBucket() + "/o/"
                        + URLEncoder.encode(objectName, StandardCharsets.UTF_8) + "?alt=media"))
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve()
                .body(byte[].class));
        return content == null ? "" : new String(content, StandardCharsets.UTF_8);
    }

    private ObjectNode instance(BatchRequest line) {
        ObjectNode instance = JSON.createObjectNode();
        if (settings.publisher() == VertexPublisher.GOOGLE) {
            instance.put("key", line.customId());
            instance.set("request", GeminiBatchTranslation.request(line.request(), GeminiParameters.VERTEX_AI));
            return instance;
        }
        instance.put("custom_id", line.customId());
        instance.set("request", AnthropicMessages.mapper().valueToTree(
                AnthropicMessages.toWireRequest(line.request(), settings.defaultMaxTokens(), false)
                        .forHostedPlatform(PLATFORM_VERSION, false)));
        return instance;
    }

    /** A failed row carries {@code "response": {}} and its error in {@code status}; a succeeded row has an empty status. */
    private static boolean failed(JsonNode line) {
        JsonNode response = line.path("response");
        return !line.path("status").asString("").isBlank() || !response.isObject() || response.isEmpty();
    }

    private BatchOutcome outcome(JsonNode line) {
        JsonNode response = line.path("response");
        if (settings.publisher() == VertexPublisher.GOOGLE) {
            String key = line.path("key").asString("");
            String model = line.path("request").path("model").asString("");
            return !failed(line)
                    ? GeminiBatchTranslation.outcome(settings.providerName(), model, key, response)
                    : BatchOutcome.failed(key, 500, "provider_error", line.path("status").asString("The provider failed this request"));
        }
        String customId = line.path("custom_id").asString("");
        if (!failed(line) && !"error".equals(response.path("type").asString(""))) {
            WireAnthropicResponse wire = AnthropicMessages.mapper().treeToValue(response, WireAnthropicResponse.class);
            return BatchOutcome.succeeded(customId, AnthropicMessages.toDomainResponse(wire));
        }
        String message = response.path("error").path("message").asString(line.path("status").asString("The provider failed this request"));
        return BatchOutcome.failed(customId, 500, "provider_error", message);
    }

    private String publisherSegment() {
        return settings.publisher() == VertexPublisher.GOOGLE ? "google" : "anthropic";
    }

    private String gcsUri(String objectName) {
        return "gs://" + settings.batchBucket() + "/" + objectName;
    }

    private static ProviderBatch toBatch(JsonNode job) {
        String status = GeminiBatchTranslation.status(job.path("state").asString(""));
        JsonNode stats = job.path("completionStats");
        long succeeded = stats.path("successfulCount").asLong(0);
        long failed = stats.path("failedCount").asLong(0);
        long incomplete = stats.path("incompleteCount").asLong(0);
        String outputDirectory = job.path("outputInfo").path("gcsOutputDirectory").asString("");
        return new ProviderBatch(job.path("name").asString(""), status,
                "completed".equals(status) && !outputDirectory.isBlank() ? outputDirectory : null,
                new BatchCounts((int) (succeeded + failed + incomplete), (int) succeeded, (int) failed));
    }

    private String token() {
        try {
            return accessToken.get();
        } catch (RuntimeException e) {
            throw new BatchProviderException(502, "No access token for provider '" + settings.providerName() + "': " + e.getMessage());
        }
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
                    "Provider '" + settings.providerName() + "' refused the batch call: " + e.getStatusText());
        } catch (RestClientException e) {
            throw new BatchProviderException(502, "Provider '" + settings.providerName() + "' is unreachable");
        }
    }
}
