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
import com.aether.gateway.core.domain.timeout.SilenceLimit;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.MonoSink;
import reactor.core.scheduler.Schedulers;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * A reactive connector on the JDK's {@link HttpClient} whose calls can
 * really be cancelled, and which gives up on a provider that is silent.
 *
 * <p>Cancelling before the response starts cancels the exchange;
 * cancelling while the body is streaming cancels the body, which closes
 * the connection. That is what lets a timeout or a client that has gone
 * away stop a stream the provider would otherwise keep open.
 *
 * <p>The response has to start, and the first bytes of its body arrive,
 * within {@code firstChunk} of the call; after that the body may be
 * silent for {@code idle} at a time. Bytes are counted, not parsed
 * chunks: a provider that sends keep-alive comments is alive. Only time
 * in which the reader was waiting for bytes counts, so a reader that has
 * stopped reading is not taken for a provider that has gone silent.
 *
 * <p>A response is an open connection until its body has been read or
 * cancelled. One that arrives when nobody will read it any more, because
 * its call was cancelled or timed out in the same moment, is therefore
 * never just dropped: its body is cancelled, which closes the
 * connection.
 *
 * <p>A reader that comes to such a body late, after its call was
 * cancelled, is sent a {@link CancellationException} (which
 * {@code WebClient} wraps in a {@code WebClientResponseException}): the
 * connection is closed and there is nothing to read. An empty body would
 * look like an answer, and saying nothing would leave a reader that is
 * still there waiting for ever. The failure says only that the call was
 * cancelled, never why, and it can arrive before the cancel has
 * returned. Whoever cancels a call for a reason of its own, such as a
 * limit that has passed, must therefore settle on that reason before it
 * cancels and ignore what comes after. {@link SilenceLimit}, through which
 * the router reads every stream, does; Reactor's {@code take(Duration)}
 * and {@code takeUntilOther} do not: they cancel first and complete
 * afterwards, so their subscriber can be sent this failure instead.
 *
 * <p>Spring's own {@code JdkClientHttpConnector} is not used because it
 * keeps reading a cancelled body until the provider ends it, and leaves
 * a cancelled exchange waiting for its response. Response cookies are
 * not parsed; no provider adapter reads them.
 */
final class CancellableJdkConnector implements ClientHttpConnector {

    /** The message of the {@link CancellationException} a late reader is sent. */
    static final String GIVEN_UP = "the call was cancelled before the body of its response was read";

    private static final Set<String> SET_BY_THE_CLIENT = Set.of("connection", "content-length", "expect", "host", "upgrade");

    private final HttpClient client;
    private final Duration firstChunk;
    private final Duration idle;
    private final DataBufferFactory buffers = DefaultDataBufferFactory.sharedInstance;

    CancellableJdkConnector(HttpClient client, Duration firstChunk, Duration idle) {
        this.client = client;
        this.firstChunk = firstChunk;
        this.idle = idle;
    }

    @Override
    public Mono<ClientHttpResponse> connect(HttpMethod method, URI uri, Function<? super ClientHttpRequest, Mono<Void>> requestCallback) {
        Request request = new Request(method, uri, buffers);
        return requestCallback.apply(request).then(Mono.defer(() -> exchange(request.getNativeRequest())));
    }

    /**
     * Three things can end the wait for a response: the response (or the
     * failure to get one), the limit, and the caller going away. Exactly
     * one of them settles the call. A response that comes second is given
     * up at once; a caller that goes away just after the response was
     * handed on gives it up too, unless its body is already being read.
     *
     * <p>Cancelling makes the client fail the exchange with "request
     * cancelled". By then nobody is listening, and Reactor logs a failure
     * that reaches nobody as an error with a stack trace, so an exchange
     * that was settled another way reports nothing more.
     */
    private Mono<ClientHttpResponse> exchange(HttpRequest request) {
        return Mono.defer(() -> {
            Handover handover = new Handover();
            return Mono.<ClientHttpResponse>create(sink -> send(request, sink, handover)).doOnCancel(handover::callerGone);
        });
    }

    private void send(HttpRequest request, MonoSink<ClientHttpResponse> sink, Handover handover) {
        long startedNanos = System.nanoTime();
        AtomicBoolean settled = new AtomicBoolean();
        CompletableFuture<HttpResponse<Flow.Publisher<List<ByteBuffer>>>> sent =
                client.sendAsync(request, HttpResponse.BodyHandlers.ofPublisher());
        Disposable limit = Schedulers.parallel().schedule(() -> {
            if (settled.compareAndSet(false, true)) {
                sent.cancel(true);
                sink.error(new TimeoutException("no response within " + firstChunk));
            }
        }, firstChunk.toNanos(), TimeUnit.NANOSECONDS);
        sink.onCancel(() -> {
            limit.dispose();
            if (settled.compareAndSet(false, true)) {
                sent.cancel(true);
            }
        });
        sent.whenComplete((response, failure) -> {
            if (response != null) {
                Body body = new Body(response.body(), leftOf(firstChunk, startedNanos));
                if (handover.offer(body) && settled.compareAndSet(false, true)) {
                    limit.dispose();
                    sink.success(response(response, body));
                } else {
                    body.giveUp();
                }
                return;
            }
            if (settled.compareAndSet(false, true)) {
                limit.dispose();
                sink.error(failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure);
            }
        });
    }

    /**
     * Where a response and a caller going away meet. A sink ignores a
     * cancel from the moment it starts to hand its value on, and an
     * operator after it that was cancelled drops that value, so neither
     * would close the connection. This hears of every cancel, whatever
     * the sink is doing. Each side leaves its mark before it looks for
     * the other's, so at least one of them sees both and gives the body
     * up; a body that is already being read is left to its reader.
     */
    private static final class Handover {
        private final AtomicBoolean gone = new AtomicBoolean();
        private final AtomicReference<Body> received = new AtomicReference<>();

        /** False when the caller has gone and the body is not to be handed on. */
        boolean offer(Body body) {
            received.set(body);
            return !gone.get();
        }

        void callerGone() {
            gone.set(true);
            Body body = received.get();
            if (body != null) {
                body.giveUp();
            }
        }
    }

    private static Duration leftOf(Duration limit, long startedNanos) {
        Duration left = limit.minusNanos(System.nanoTime() - startedNanos);
        return left.isNegative() || left.isZero() ? Duration.ofMillis(1) : left;
    }

    private ClientHttpResponse response(HttpResponse<Flow.Publisher<List<ByteBuffer>>> response, Body body) {
        HttpHeaders headers = new HttpHeaders();
        response.headers().map().forEach(headers::addAll);
        MultiValueMap<String, ResponseCookie> noCookies = new LinkedMultiValueMap<>();
        return new AbstractClientHttpResponse(HttpStatusCode.valueOf(response.statusCode()),
                HttpHeaders.readOnlyHttpHeaders(headers), noCookies, body.read()) {
        };
    }

    /**
     * A response's body, which is read once or given up once, whichever
     * comes first. Giving it up subscribes to it and cancels at once:
     * the only way to make the client close a connection whose body
     * nobody has subscribed to.
     */
    private final class Body {
        private final Flow.Publisher<List<ByteBuffer>> bytes;
        private final Duration leftForTheFirstBytes;
        private final AtomicBoolean claimed = new AtomicBoolean();

        private Body(Flow.Publisher<List<ByteBuffer>> bytes, Duration leftForTheFirstBytes) {
            this.bytes = bytes;
            this.leftForTheFirstBytes = leftForTheFirstBytes;
        }

        Flux<DataBuffer> read() {
            return Flux.defer(() -> claimed.compareAndSet(false, true) ? bounded() : givenUp());
        }

        void giveUp() {
            if (claimed.compareAndSet(false, true)) {
                bytes.subscribe(new Flow.Subscriber<>() {
                    @Override
                    public void onSubscribe(Flow.Subscription subscription) {
                        subscription.cancel();
                    }

                    @Override
                    public void onNext(List<ByteBuffer> ignored) {
                    }

                    @Override
                    public void onError(Throwable ignored) {
                    }

                    @Override
                    public void onComplete() {
                    }
                });
            }
        }

        private Flux<DataBuffer> bounded() {
            Flow.Publisher<List<ByteBuffer>> watched = SilenceLimit.on(bytes, leftForTheFirstBytes, idle,
                    () -> new TimeoutException("the stream did not start within its limit (first chunk " + firstChunk + ")"),
                    () -> new TimeoutException("the stream was silent for longer than its limit (idle " + idle + ")"));
            return JdkFlowAdapter.flowPublisherToFlux(watched)
                    .flatMapIterable(Function.identity())
                    .map(buffers::wrap)
                    .doOnDiscard(DataBuffer.class, DataBufferUtils::release);
        }

        /**
         * What a reader gets that comes after the body was given up. The
         * failure is sent only when it is asked for, so a reader that has
         * itself gone away is not sent a failure nobody would receive.
         */
        private static Flux<DataBuffer> givenUp() {
            return Flux.generate(sink -> sink.error(
                    new CancellationException(GIVEN_UP)));
        }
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
