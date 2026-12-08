package com.aether.gateway.providers.bedrock;

import com.aether.gateway.providers.AttachmentSupport;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.StreamFailures;
import com.aether.gateway.providers.anthropic.AnthropicMessages;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Clock;
import java.util.Optional;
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
    }

    @Override
    public String providerName() {
        return settings.providerName();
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
        if (settings.credentials() == null) {
            return new ProviderResponse.ProviderError(
                    "provider_credentials_missing", BedrockTransport.missingCredentialsMessage(settings), 401, false);
        }
        var call = signedCall(request, "/converse");
        try {
            byte[] responseBody = restClient.post()
                    .uri(call.uri())
                    .headers(headers -> call.headers().forEach(headers::set))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(call.body())
                    .retrieve()
                    .body(byte[].class);
            return new ProviderResponse.Completion(ConverseTranslation.toDomainResponse(
                    ConverseTranslation.json().readTree(responseBody), responseId(), request.model(), clock.instant().getEpochSecond()));
        } catch (HttpStatusCodeException e) {
            int status = e.getStatusCode().value();
            return new ProviderResponse.ProviderError("provider_error", e.getMessage(), status, AnthropicMessages.isRetryable(status));
        } catch (RestClientException e) {
            return new ProviderResponse.ProviderError("provider_unreachable", e.getMessage(), 502, true);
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
        if (settings.credentials() == null) {
            return failed(new ProviderStreamException(
                    401, "provider_credentials_missing", BedrockTransport.missingCredentialsMessage(settings), false));
        }
        var call = signedCall(request, "/converse-stream");
        Flux<DataBuffer> body = webClient.post()
                .uri(call.uri())
                .headers(headers -> call.headers().forEach(headers::set))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(BedrockTransport.EVENT_STREAM)
                .bodyValue(call.body())
                .retrieve()
                .bodyToFlux(DataBuffer.class);
        var chunks = ConverseStreamTranslation.chunks(BedrockTransport.messages(body), responseId());
        return JdkFlowAdapter.publisherToFlowPublisher(chunks.onErrorMap(StreamFailures::translate));
    }

    private static Flow.Publisher<ProviderResponse.StreamChunk> failed(ProviderStreamException failure) {
        return JdkFlowAdapter.publisherToFlowPublisher(Flux.error(failure));
    }

    private BedrockTransport.SignedCall signedCall(ChatCompletionRequest request, String action) {
        return BedrockTransport.sign(settings, clock.instant(), request.model(), action, ConverseTranslation.requestBody(request));
    }

    private String responseId() {
        return settings.providerName() + "-" + System.nanoTime();
    }
}
