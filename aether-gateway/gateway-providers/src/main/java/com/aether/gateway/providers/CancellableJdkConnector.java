package com.aether.gateway.providers;

import org.reactivestreams.Publisher;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseCookie;
import org.springframework.http.client.reactive.AbstractClientHttpRequest;
import org.springframework.http.client.reactive.AbstractClientHttpResponse;
import org.springframework.http.client.reactive.ClientHttpConnector;
import org.springframework.http.client.reactive.ClientHttpRequest;
import org.springframework.http.client.reactive.ClientHttpResponse;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Issue #193: a reactive connector on the JDK's {@link HttpClient} whose
 * calls can really be cancelled. Cancelling before the response starts
 * cancels the exchange; cancelling while the body is streaming cancels
 * the body, which closes the connection. That is what lets a timeout or a
 * client that has gone away stop a stream the provider would otherwise
 * keep open.
 *
 * <p>Spring's own {@code JdkClientHttpConnector} is not used because it
 * does neither: it keeps reading a cancelled body until the provider
 * ends it, and leaves a cancelled exchange waiting for its response.
 * Response cookies are not parsed; no provider adapter reads them.
 */
final class CancellableJdkConnector implements ClientHttpConnector {

    private static final Set<String> SET_BY_THE_CLIENT = Set.of("connection", "content-length", "expect", "host", "upgrade");

    private final HttpClient client;
    private final DataBufferFactory buffers = DefaultDataBufferFactory.sharedInstance;

    CancellableJdkConnector(HttpClient client) {
        this.client = client;
    }

    @Override
    public Mono<ClientHttpResponse> connect(HttpMethod method, URI uri, Function<? super ClientHttpRequest, Mono<Void>> requestCallback) {
        Request request = new Request(method, uri, buffers);
        return requestCallback.apply(request).then(Mono.defer(() -> exchange(request.getNativeRequest())).map(this::response));
    }

    /**
     * Cancelling makes the client fail the exchange with "request
     * cancelled". By then nobody is listening, and Reactor logs a failure
     * that reaches nobody as an error with a stack trace, so an exchange
     * that was cancelled reports nothing more.
     */
    private Mono<HttpResponse<Flow.Publisher<List<ByteBuffer>>>> exchange(HttpRequest request) {
        return Mono.create(sink -> {
            AtomicBoolean cancelled = new AtomicBoolean();
            CompletableFuture<HttpResponse<Flow.Publisher<List<ByteBuffer>>>> sent =
                    client.sendAsync(request, HttpResponse.BodyHandlers.ofPublisher());
            sink.onCancel(() -> {
                cancelled.set(true);
                sent.cancel(true);
            });
            sent.whenComplete((response, failure) -> {
                if (cancelled.get()) {
                    return;
                }
                if (failure == null) {
                    sink.success(response);
                    return;
                }
                sink.error(failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure);
            });
        });
    }

    private ClientHttpResponse response(HttpResponse<Flow.Publisher<List<ByteBuffer>>> response) {
        HttpHeaders headers = new HttpHeaders();
        response.headers().map().forEach(headers::addAll);
        MultiValueMap<String, ResponseCookie> noCookies = new LinkedMultiValueMap<>();
        Flux<DataBuffer> body = JdkFlowAdapter.flowPublisherToFlux(response.body())
                .flatMapIterable(Function.identity())
                .map(buffers::wrap)
                .doOnDiscard(DataBuffer.class, DataBufferUtils::release);
        return new AbstractClientHttpResponse(HttpStatusCode.valueOf(response.statusCode()),
                HttpHeaders.readOnlyHttpHeaders(headers), noCookies, body) {
        };
    }

    private static final class Request extends AbstractClientHttpRequest {
        private final HttpMethod method;
        private final URI uri;
        private final DataBufferFactory buffers;
        private final HttpRequest.Builder builder;

        private Request(HttpMethod method, URI uri, DataBufferFactory buffers) {
            this.method = method;
            this.uri = uri;
            this.buffers = buffers;
            this.builder = HttpRequest.newBuilder(uri);
        }

        @Override
        public HttpMethod getMethod() {
            return method;
        }

        @Override
        public URI getURI() {
            return uri;
        }

        @Override
        public DataBufferFactory bufferFactory() {
            return buffers;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getNativeRequest() {
            return (T) builder.build();
        }

        @Override
        public Mono<Void> writeWith(Publisher<? extends DataBuffer> body) {
            return doCommit(() -> {
                builder.method(method.name(), bodyPublisher(body));
                return Mono.empty();
            });
        }

        @Override
        public Mono<Void> writeAndFlushWith(Publisher<? extends Publisher<? extends DataBuffer>> body) {
            return writeWith(Flux.from(body).flatMap(Function.identity()));
        }

        @Override
        public Mono<Void> setComplete() {
            return doCommit(() -> {
                builder.method(method.name(), HttpRequest.BodyPublishers.noBody());
                return Mono.empty();
            });
        }

        @Override
        protected void applyHeaders() {
            getHeaders().headerSet().stream()
                    .filter(header -> !SET_BY_THE_CLIENT.contains(header.getKey().toLowerCase(Locale.ROOT)))
                    .forEach(header -> header.getValue().forEach(value -> builder.header(header.getKey(), value)));
            if (!getHeaders().containsHeader(HttpHeaders.ACCEPT)) {
                builder.header(HttpHeaders.ACCEPT, "*/*");
            }
        }

        @Override
        protected void applyCookies() {
            MultiValueMap<String, HttpCookie> cookies = getCookies();
            if (!cookies.isEmpty()) {
                builder.header(HttpHeaders.COOKIE, cookies.values().stream()
                        .flatMap(List::stream).map(HttpCookie::toString).collect(Collectors.joining(";")));
            }
        }

        private HttpRequest.BodyPublisher bodyPublisher(Publisher<? extends DataBuffer> body) {
            Publisher<ByteBuffer> bytes = body instanceof Mono
                    ? Mono.from(body).map(Request::copyOf)
                    : Flux.from(body).map(Request::copyOf);
            Flow.Publisher<ByteBuffer> flow = JdkFlowAdapter.publisherToFlowPublisher(bytes);
            long length = getHeaders().getContentLength();
            return length > 0 ? HttpRequest.BodyPublishers.fromPublisher(flow, length) : HttpRequest.BodyPublishers.fromPublisher(flow);
        }

        private static ByteBuffer copyOf(DataBuffer buffer) {
            ByteBuffer copy = ByteBuffer.allocate(buffer.readableByteCount());
            buffer.toByteBuffer(copy);
            return copy;
        }
    }
}
