package com.aether.gateway.providers.bedrock;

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
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.net.URI;
import java.time.Clock;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.Flow;

public class BedrockAdapter implements ProviderAdapter {

    private static final String PLATFORM_VERSION = "bedrock-2023-05-31";
    private static final String SERVICE = "bedrock";
    private static final MediaType EVENT_STREAM = MediaType.parseMediaType("application/vnd.amazon.eventstream");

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
        Optional<String> unsupportedFormat = AnthropicMessages.unsupportedResponseFormat(request);
        if (unsupportedFormat.isPresent()) {
            return new ProviderResponse.ProviderError(AnthropicMessages.RESPONSE_FORMAT_NOT_SUPPORTED, unsupportedFormat.get(), 400, false);
        }
        if (settings.credentials() == null) {
            return new ProviderResponse.ProviderError("provider_credentials_missing", missingCredentialsMessage(), 401, false);
        }
        SignedCall call = signedCall(request, "/invoke", false);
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
        Optional<String> unsupportedFormat = AnthropicMessages.unsupportedResponseFormat(request);
        if (unsupportedFormat.isPresent()) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.error(new ProviderStreamException(
                    400, AnthropicMessages.RESPONSE_FORMAT_NOT_SUPPORTED, unsupportedFormat.get(), false)));
        }
        if (settings.credentials() == null) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.error(
                    new ProviderStreamException(401, "provider_credentials_missing", missingCredentialsMessage(), false)));
        }
        SignedCall call = signedCall(request, "/invoke-with-response-stream", true);
        Flux<WireAnthropicStreamEvent> events = webClient.post()
                .uri(call.uri())
                .headers(headers -> call.headers().forEach(headers::set))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(EVENT_STREAM)
                .bodyValue(call.body())
                .retrieve()
                .bodyToFlux(DataBuffer.class)
                .map(BedrockAdapter::drain)
                .scan(EventStreamDecoder.decode(new byte[0]), (previous, bytes) -> EventStreamDecoder.decode(concat(previous.remainder(), bytes)))
                .concatMapIterable(EventStreamDecoder.Result::messages)
                .map(BedrockAdapter::toAnthropicEvent);
        var chunks = AnthropicStreamTranslation.chunks(events, settings.providerName() + "-" + System.nanoTime());
        return JdkFlowAdapter.publisherToFlowPublisher(chunks.onErrorMap(StreamFailures::translate));
    }

    private String missingCredentialsMessage() {
        return "No AWS credentials configured for provider '" + settings.providerName() + "'";
    }

    private record SignedCall(URI uri, Map<String, String> headers, byte[] body) {
    }

    private SignedCall signedCall(ChatCompletionRequest request, String action, boolean stream) {
        byte[] body = AnthropicMessages.mapper().writeValueAsBytes(
                AnthropicMessages.toWireRequest(request, settings.defaultMaxTokens(), stream).forHostedPlatform(PLATFORM_VERSION, false));
        URI base = URI.create(settings.baseUrl());
        String path = nullToEmpty(base.getRawPath()) + "/model/" + SigV4Signer.uriEncode(request.model()) + action;
        var toSign = new SigV4Request("POST", base.getRawAuthority(), path, "",
                Map.of("Content-Type", MediaType.APPLICATION_JSON_VALUE), body);
        Map<String, String> signed = SigV4Signer.sign(toSign, settings.credentials(), new SigV4Scope(settings.region(), SERVICE), clock.instant());
        return new SignedCall(URI.create(base.getScheme() + "://" + base.getRawAuthority() + path), signed, body);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static WireAnthropicStreamEvent toAnthropicEvent(EventStreamDecoder.Message message) {
        Map<String, String> headers = message.headers();
        if ("exception".equals(headers.get(":message-type")) || "error".equals(headers.get(":message-type"))) {
            String type = headers.getOrDefault(":exception-type", headers.get(":error-code"));
            String detail = AnthropicMessages.mapper().readTree(message.payload()).path("message").asString("");
            throw BedrockStreamExceptions.toFailure(type, detail);
        }
        String encoded = AnthropicMessages.mapper().readTree(message.payload()).path("bytes").asString();
        return AnthropicMessages.mapper().readValue(Base64.getDecoder().decode(encoded), WireAnthropicStreamEvent.class);
    }

    private static byte[] drain(DataBuffer buffer) {
        try {
            byte[] bytes = new byte[buffer.readableByteCount()];
            buffer.read(bytes);
            return bytes;
        } finally {
            DataBufferUtils.release(buffer);
        }
    }

    private static byte[] concat(byte[] first, byte[] second) {
        byte[] joined = new byte[first.length + second.length];
        System.arraycopy(first, 0, joined, 0, first.length);
        System.arraycopy(second, 0, joined, first.length, second.length);
        return joined;
    }
}
