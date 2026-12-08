package com.aether.gateway.providers.bedrock;

import com.aether.gateway.providers.AttachmentSupport;
import com.aether.gateway.core.sigv4.SigV4Signer;
import com.aether.gateway.core.sigv4.SigV4Request;
import com.aether.gateway.core.sigv4.SigV4Scope;

import java.util.Optional;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.StreamFailures;
import com.aether.gateway.providers.anthropic.AnthropicMessages;
import com.aether.gateway.providers.anthropic.AnthropicStreamTranslation;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicResponse;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicStreamEvent;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Clock;
import java.util.Base64;
import java.util.concurrent.Flow;

public class BedrockAdapter implements ProviderAdapter {

    private static final AttachmentSupport ATTACHMENTS = AttachmentSupport.INLINE_ONLY;

    private static final String PLATFORM_VERSION = "bedrock-2023-05-31";

    private final BedrockSettings settings;
    private final Clock clock;
    private final RestClient restClient;
    private final WebClient webClient;

    public BedrockAdapter(BedrockSettings settings, Clock clock, RestClient.Builder restBuilder, WebClient.Builder webBuilder) {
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
        Optional<String> unsupportedFormat = AnthropicMessages.unsupportedResponseFormat(request);
        if (unsupportedFormat.isPresent()) {
            return new ProviderResponse.ProviderError(AnthropicMessages.RESPONSE_FORMAT_NOT_SUPPORTED, unsupportedFormat.get(), 400, false);
        }
        if (settings.credentials() == null) {
            return new ProviderResponse.ProviderError(
                    "provider_credentials_missing", BedrockTransport.missingCredentialsMessage(settings), 401, false);
        }
        var call = signedCall(request, "/invoke", false);
        try {
            byte[] responseBody = restClient.post()
                    .uri(call.uri())
                    .headers(headers -> call.headers().forEach(headers::set))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(call.body())
                    .retrieve()
                    .body(byte[].class);
            WireAnthropicResponse wire = AnthropicMessages.mapper().readValue(responseBody, WireAnthropicResponse.class);
            return new ProviderResponse.Completion(AnthropicMessages.toDomainResponse(wire));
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
        Optional<String> unsupportedFormat = AnthropicMessages.unsupportedResponseFormat(request);
        if (unsupportedFormat.isPresent()) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.error(new ProviderStreamException(
                    400, AnthropicMessages.RESPONSE_FORMAT_NOT_SUPPORTED, unsupportedFormat.get(), false)));
        }
        if (settings.credentials() == null) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.error(new ProviderStreamException(
                    401, "provider_credentials_missing", BedrockTransport.missingCredentialsMessage(settings), false)));
        }
        var call = signedCall(request, "/invoke-with-response-stream", true);
        Flux<DataBuffer> body = webClient.post()
                .uri(call.uri())
                .headers(headers -> call.headers().forEach(headers::set))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(BedrockTransport.EVENT_STREAM)
                .bodyValue(call.body())
                .retrieve()
                .bodyToFlux(DataBuffer.class);
        Flux<WireAnthropicStreamEvent> events = BedrockTransport.messages(body).map(BedrockAdapter::toAnthropicEvent);
        var chunks = AnthropicStreamTranslation.chunks(events, settings.providerName() + "-" + System.nanoTime());
        return JdkFlowAdapter.publisherToFlowPublisher(chunks.onErrorMap(StreamFailures::translate));
    }

    private BedrockTransport.SignedCall signedCall(ChatCompletionRequest request, String action, boolean stream) {
        byte[] body = AnthropicMessages.mapper().writeValueAsBytes(
                AnthropicMessages.toWireRequest(request, settings.defaultMaxTokens(), stream).forHostedPlatform(PLATFORM_VERSION, false));
        return BedrockTransport.sign(settings, clock.instant(), request.model(), action, body);
    }

    private static WireAnthropicStreamEvent toAnthropicEvent(EventStreamDecoder.Message message) {
        String encoded = AnthropicMessages.mapper().readTree(message.payload()).path("bytes").asString();
        return AnthropicMessages.mapper().readValue(Base64.getDecoder().decode(encoded), WireAnthropicStreamEvent.class);
    }
}
