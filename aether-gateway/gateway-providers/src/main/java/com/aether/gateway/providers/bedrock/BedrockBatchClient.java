package com.aether.gateway.providers.bedrock;

import com.aether.gateway.providers.UpstreamHttp;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.batch.BatchCounts;
import com.aether.gateway.core.domain.batch.BatchOutcome;
import com.aether.gateway.core.domain.batch.BatchProviderException;
import com.aether.gateway.core.domain.batch.BatchRequest;
import com.aether.gateway.core.domain.batch.BatchResults;
import com.aether.gateway.core.domain.batch.BatchSubmission;
import com.aether.gateway.core.domain.batch.ProviderBatch;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.sigv4.SigV4Request;
import com.aether.gateway.core.sigv4.SigV4Scope;
import com.aether.gateway.core.sigv4.SigV4Signer;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Issue #26: Amazon Bedrock batch inference. Bedrock reads batch input
 * from S3 and writes results there, so the gateway writes each batch's
 * records ({@code recordId} and {@code modelInput}) to the configured
 * S3 location, starts a model invocation job on it, and reads the job's
 * {@code .jsonl.out} file back. The {@link Format} decides whether
 * records carry InvokeModel bodies (the {@code bedrock} type) or Converse
 * bodies (the {@code bedrock-converse} type).
 */
final class BedrockBatchClient implements BatchCapability {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String INPUT_FILE = "input.jsonl";

    /** How one provider type writes a batch record's model input and reads its model output. */
    interface Format {
        /** Null for InvokeModel, Bedrock's default; {@code Converse} otherwise. */
        String invocationType();

        JsonNode modelInput(ChatCompletionRequest request);

        ChatCompletionResponse response(JsonNode modelOutput, String recordId);
    }

    private record S3Location(String bucket, String key) {
        static S3Location parse(String uri) {
            String rest = uri.substring("s3://".length());
            int slash = rest.indexOf('/');
            return slash < 0 ? new S3Location(rest, "") : new S3Location(rest.substring(0, slash), rest.substring(slash + 1));
        }

        String uri() {
            return "s3://" + bucket + "/" + key;
        }
    }

    private final BedrockSettings settings;
    private final BedrockBatchSettings batch;
    private final Format format;
    private final Clock clock;
    private final RestClient restClient;

    BedrockBatchClient(BedrockSettings settings, Format format, Clock clock, RestClient.Builder restBuilder) {
        this.settings = settings;
        this.batch = settings.batch();
        this.format = format;
        this.clock = clock;
        this.restClient = UpstreamHttp.forBatchTransfers(restBuilder).build();
    }

    @Override
    public boolean storesInput() {
        return false;
    }

    @Override
    public ProviderBatch create(BatchSubmission submission, String endpoint, String completionWindow) {
        List<BatchRequest> requests = submission.requests();
        if (requests.isEmpty()) {
            throw new BatchProviderException(400, "A Bedrock batch needs at least one request");
        }
        String folder = UUID.randomUUID().toString().replace("-", "");
        S3Location root = S3Location.parse(batch.storageUri());
        String prefix = root.key().isEmpty() || root.key().endsWith("/") ? root.key() + folder + "/" : root.key() + "/" + folder + "/";
        var input = new S3Location(root.bucket(), prefix + INPUT_FILE);
        var output = new S3Location(root.bucket(), prefix + "output/");
        putObject(input, records(requests));

        ObjectNode body = JSON.createObjectNode();
        body.put("jobName", "aether-" + folder);
        body.put("roleArn", batch.roleArn());
        body.put("modelId", requests.getFirst().request().model());
        if (format.invocationType() != null) {
            body.put("modelInvocationType", format.invocationType());
        }
        body.putObject("inputDataConfig").putObject("s3InputDataConfig").put("s3Uri", input.uri());
        body.putObject("outputDataConfig").putObject("s3OutputDataConfig").put("s3Uri", output.uri());
        JsonNode created = JSON.readTree(controlPlane(HttpMethod.POST, "/model-invocation-job",
                JSON.writeValueAsBytes(body)));
        return new ProviderBatch(created.path("jobArn").asString(), "validating", null, new BatchCounts(requests.size(), 0, 0));
    }

    @Override
    public ProviderBatch retrieve(String providerBatchId) {
        JsonNode job = JSON.readTree(controlPlane(HttpMethod.GET, jobPath(providerBatchId), new byte[0]));
        String bedrockStatus = job.path("status").asString("");
        String status = openAiStatus(bedrockStatus);
        var counts = new BatchCounts(job.path("totalRecordCount").asInt(0), job.path("successRecordCount").asInt(0),
                job.path("errorRecordCount").asInt(0));
        boolean hasOutput = switch (bedrockStatus) {
            case "Completed", "PartiallyCompleted", "Stopped" -> true;
            default -> false;
        };
        String output = hasOutput ? outputFolder(job, providerBatchId) + INPUT_FILE + ".out" : null;
        return new ProviderBatch(providerBatchId, status, output, counts);
    }

    @Override
    public ProviderBatch cancel(String providerBatchId) {
        controlPlane(HttpMethod.POST, jobPath(providerBatchId) + "/stop", new byte[0]);
        return retrieve(providerBatchId);
    }

    @Override
    public BatchResults results(String providerOutputFileId) {
        byte[] object;
        try {
            object = getObject(S3Location.parse(providerOutputFileId));
        } catch (BatchProviderException e) {
            if (e.status() == 404) {
                return BatchResults.of(java.util.List.of());
            }
            throw e;
        }
        String content = new String(object, StandardCharsets.UTF_8);
        return BatchResults.of(content.lines()
                .filter(line -> !line.isBlank())
                .map(JSON::readTree)
                .map(this::outcome)
                .toList());
    }

    static String openAiStatus(String bedrockStatus) {
        return switch (bedrockStatus) {
            case "InProgress" -> "in_progress";
            case "Stopping" -> "cancelling";
            case "Stopped" -> "cancelled";
            case "Completed", "PartiallyCompleted" -> "completed";
            case "Failed" -> "failed";
            case "Expired" -> "expired";
            default -> "validating";
        };
    }

    private BatchOutcome outcome(JsonNode record) {
        String recordId = record.path("recordId").asString("");
        JsonNode error = record.path("error");
        if (error.isObject() || !record.path("modelOutput").isObject()) {
            int status = error.path("errorCode").asInt(500);
            return BatchOutcome.failed(recordId, status, "provider_error", error.path("errorMessage").asString("No model output"));
        }
        return BatchOutcome.succeeded(recordId, format.response(record.path("modelOutput"), recordId));
    }

    private byte[] records(List<BatchRequest> requests) {
        StringBuilder jsonl = new StringBuilder();
        requests.forEach(request -> {
            ObjectNode record = JSON.createObjectNode();
            record.put("recordId", request.customId());
            record.set("modelInput", format.modelInput(request.request()));
            jsonl.append(JSON.writeValueAsString(record)).append('\n');
        });
        return jsonl.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String outputFolder(JsonNode job, String jobArn) {
        String output = job.path("outputDataConfig").path("s3OutputDataConfig").path("s3Uri").asString("");
        String base = output.endsWith("/") ? output : output + "/";
        return base + jobArn.substring(jobArn.lastIndexOf('/') + 1) + "/";
    }

    private static String jobPath(String jobArn) {
        return "/model-invocation-job/" + SigV4Signer.uriEncode(jobArn);
    }

    private byte[] controlPlane(HttpMethod method, String path, byte[] body) {
        return send(method, batch.controlPlaneUrl(settings.region()), path, "", body, "bedrock", Map.of("Content-Type", "application/json"));
    }

    private void putObject(S3Location location, byte[] body) {
        send(HttpMethod.PUT, batch.s3Url(settings.region()), s3Path(location), "", body, "s3",
                Map.of("Content-Type", "application/jsonl", "x-amz-content-sha256", sha256Hex(body)));
    }

    private byte[] getObject(S3Location location) {
        return send(HttpMethod.GET, batch.s3Url(settings.region()), s3Path(location), "", new byte[0], "s3",
                Map.of("x-amz-content-sha256", sha256Hex(new byte[0])));
    }

    private static String s3Path(S3Location location) {
        return "/" + location.bucket() + "/" + location.key();
    }

    private byte[] send(HttpMethod method, String baseUrl, String path, String query, byte[] body, String service,
                        Map<String, String> headers) {
        URI base = URI.create(baseUrl);
        String fullPath = (base.getRawPath() == null ? "" : base.getRawPath()) + path;
        Map<String, String> allHeaders = new LinkedHashMap<>(headers);
        try {
            var toSign = new SigV4Request(method.name(), base.getRawAuthority(), fullPath, query, allHeaders, body);
            allHeaders.putAll(SigV4Signer.sign(toSign, BedrockTransport.credentials(settings),
                    new SigV4Scope(settings.region(), service), clock.instant()));
        } catch (ProviderStreamException e) {
            throw new BatchProviderException(e.httpStatus(), e.getMessage());
        }
        URI uri = URI.create(base.getScheme() + "://" + base.getRawAuthority() + fullPath + (query.isEmpty() ? "" : "?" + query));
        try {
            RestClient.RequestBodySpec request = restClient.method(method).uri(uri).headers(h -> allHeaders.forEach(h::set));
            if (method != HttpMethod.GET) {
                request = request.body(body);
            }
            byte[] response = request.retrieve().body(byte[].class);
            return response == null ? new byte[0] : response;
        } catch (HttpStatusCodeException e) {
            throw new BatchProviderException(e.getStatusCode().value(),
                    "Provider '" + settings.providerName() + "' refused the batch call: " + e.getStatusText());
        } catch (RestClientException e) {
            throw new BatchProviderException(502, "Provider '" + settings.providerName() + "' is unreachable");
        }
    }

    private static String sha256Hex(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
