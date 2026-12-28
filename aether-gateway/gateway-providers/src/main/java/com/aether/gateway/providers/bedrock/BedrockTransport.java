package com.aether.gateway.providers.bedrock;

import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.SigV4Request;
import com.aether.gateway.core.sigv4.SigV4Scope;
import com.aether.gateway.core.sigv4.SigV4Signer;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;

final class BedrockTransport {

    static final MediaType EVENT_STREAM = MediaType.parseMediaType("application/vnd.amazon.eventstream");
    private static final String SERVICE = "bedrock";

    private BedrockTransport() {
    }

    record SignedCall(URI uri, Map<String, String> headers, byte[] body) {
    }

    static SignedCall sign(BedrockSettings settings, AwsCredentials credentials, Instant now, String model, String action, byte[] body) {
        URI base = URI.create(settings.baseUrl());
        String path = nullToEmpty(base.getRawPath()) + "/model/" + SigV4Signer.uriEncode(model) + action;
        var toSign = new SigV4Request("POST", base.getRawAuthority(), path, "",
                Map.of("Content-Type", MediaType.APPLICATION_JSON_VALUE), body);
        Map<String, String> signed = SigV4Signer.sign(toSign, credentials, new SigV4Scope(settings.region(), SERVICE), now);
        return new SignedCall(URI.create(base.getScheme() + "://" + base.getRawAuthority() + path), signed, body);
    }

    static AwsCredentials credentials(BedrockSettings settings) {
        Optional<AwsCredentials> resolved;
        try {
            resolved = settings.credentials().resolve();
        } catch (CancellationException givenUpOn) {
            throw givenUpOn;
        } catch (RuntimeException e) {
            throw UpstreamFailure.of(502, "provider_auth_unavailable",
                    "Cannot obtain AWS credentials for provider '" + settings.providerName() + "': " + e.getMessage()).asStreamException();
        }
        return resolved.orElseThrow(() -> UpstreamFailure.of(401, "provider_credentials_missing",
                "No AWS credentials configured for provider '" + settings.providerName() + "'").asStreamException());
    }

    /**
     * The messages of a streamed call. It is signed when it is
     * subscribed to and away from the subscriber's thread, because
     * signing may first fetch credentials over the network: that wait is
     * part of the stream, held to its limits and given up on with it.
     */
    static Flux<EventStreamDecoder.Message> stream(WebClient webClient, Callable<SignedCall> signing) {
        return messages(Mono.fromCallable(signing)
                .subscribeOn(Schedulers.boundedElastic())
                .flatMapMany(call -> webClient.post()
                        .uri(call.uri())
                        .headers(headers -> call.headers().forEach(headers::set))
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(EVENT_STREAM)
                        .bodyValue(call.body())
                        .retrieve()
                        .bodyToFlux(DataBuffer.class)));
    }

    private static Flux<EventStreamDecoder.Message> messages(Flux<DataBuffer> buffers) {
        return buffers
                .map(BedrockTransport::drain)
                .scan(EventStreamDecoder.decode(new byte[0]), (previous, bytes) -> EventStreamDecoder.decode(concat(previous.remainder(), bytes)))
                .concatMapIterable(EventStreamDecoder.Result::messages)
                .map(BedrockStreamExceptions::rejectingFailures);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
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
