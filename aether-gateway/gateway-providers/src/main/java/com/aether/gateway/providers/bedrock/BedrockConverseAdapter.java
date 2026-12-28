package com.aether.gateway.providers.bedrock;

import tools.jackson.databind.JsonNode;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.providers.ReportedErrors;
import com.aether.gateway.providers.UpstreamFailures;
import com.aether.gateway.providers.AttachmentSupport;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.StreamFailures;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Clock;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Flow;

public class BedrockConverseAdapter implements ProviderAdapter {

    private static final AttachmentSupport ATTACHMENTS = AttachmentSupport.INLINE_ONLY;

    private final BedrockSettings settings;
    private final Clock clock;
    private final RestClient restClient;
    private final WebClient webClient;

    public BedrockConverseAdapter(BedrockSettings settings, Clock clock, RestClient.Builder restBuilder, WebClient.Builder webBuilder) {
        this.settings = settings;
        this.clock = clock;
        this.restClient = restBuilder.build();
        this.webClient = webBuilder.build();
        this.batches = settings.batchConfigured()
                ? java.util.Optional.of(new BedrockBatchClient(settings, new BedrockBatchClient.Format() {
                    @Override
                    public String invocationType() {
                        return "Converse";
                    }

                    @Override
                    public tools.jackson.databind.JsonNode modelInput(ChatCompletionRequest request) {
                        return ConverseTranslation.json().readTree(ConverseTranslation.requestBody(request));
                    }

                    @Override
                    public com.aether.gateway.core.domain.ChatCompletionResponse response(tools.jackson.databind.JsonNode modelOutput,
                                                                                         String recordId) {
                        return ConverseTranslation.toDomainResponse(modelOutput, settings.providerName() + "-" + recordId,
                                settings.providerName(), clock.instant().getEpochSecond());
                    }
                }, clock, restBuilder.clone()))
                : java.util.Optional.empty();
    }

    private final java.util.Optional<com.aether.gateway.core.port.BatchCapability> batches;

    /** Bedrock batch inference in Converse format, when an S3 location and service role are configured. */
    @Override
    public java.util.Optional<com.aether.gateway.core.port.BatchCapability> batches() {
        return batches;
    }

    @Override
    public String providerName() {
        return settings.providerName();
    }

    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        return ConverseTranslation.PARAMETERS.ignoredIn(request);
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        java.util.Optional<ProviderResponse.ProviderError> refusedContent = ATTACHMENTS.refusalError(providerName(), request);
        if (refusedContent.isPresent()) {
            return refusedContent.get();
        }
        Optional<ConverseTranslation.Refusal> refusal = ConverseTranslation.refusal(request);
        if (refusal.isPresent()) {
            return new ProviderResponse.ProviderError(refusal.get().errorCode(), refusal.get().message(), 400, false);
        }
        BedrockTransport.SignedCall call;
        try {
            call = signed(request, "/converse", ConverseTranslation.requestBody(request));
        } catch (ProviderStreamException e) {
            return UpstreamFailure.from(e).asProviderError();
        }
        try {
            byte[] responseBody = restClient.post()
                    .uri(call.uri())
                    .headers(headers -> call.headers().forEach(headers::set))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(call.body())
                    .retrieve()
                    .body(byte[].class);
            JsonNode response = ConverseTranslation.json().readTree(UpstreamFailures.requireBody(responseBody));
            ReportedErrors.requireNoneInAwsBody(response);
            ConverseTranslation.requireNotBlocked(response.path("stopReason").asString(null), response);
            if (response.at("/output/message").isMissingNode()) {
                ConverseTranslation.requireNotWithheld(response);
                throw UpstreamFailures.unusable("The provider's response has no output message");
            }
            return UpstreamFailures.completion(ConverseTranslation.toDomainResponse(
                    response, responseId(), request.model(), clock.instant().getEpochSecond()));
        } catch (RuntimeException e) {
            return UpstreamFailures.classify(e).asProviderError();
        }
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        java.util.Optional<com.aether.gateway.core.domain.ProviderStreamException> refusedStream =
                ATTACHMENTS.refusalStreamError(providerName(), request);
        if (refusedStream.isPresent()) {
            return reactor.adapter.JdkFlowAdapter.publisherToFlowPublisher(reactor.core.publisher.Flux.error(refusedStream.get()));
        }
        Optional<ConverseTranslation.Refusal> refusal = ConverseTranslation.refusal(request);
        if (refusal.isPresent()) {
            return failed(new ProviderStreamException(400, refusal.get().errorCode(), refusal.get().message(), false));
        }
        byte[] body = ConverseTranslation.requestBody(request);
        var messages = BedrockTransport.stream(webClient, () -> signed(request, "/converse-stream", body));
        var chunks = ConverseStreamTranslation.chunks(messages, responseId());
        return StreamFailures.publish(chunks);
    }

    private static Flow.Publisher<ProviderResponse.StreamChunk> failed(ProviderStreamException failure) {
        return JdkFlowAdapter.publisherToFlowPublisher(Flux.error(failure));
    }

    private BedrockTransport.SignedCall signed(ChatCompletionRequest request, String action, byte[] body) {
        return BedrockTransport.sign(settings, BedrockTransport.credentials(settings), clock.instant(), request.model(), action, body);
    }

    private String responseId() {
        return settings.providerName() + "-" + System.nanoTime();
    }
}
