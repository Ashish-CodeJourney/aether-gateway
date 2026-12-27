package com.aether.gateway.providers;

import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeoutException;

/**
 * Issue #193 (ADR-038): the HTTP clients the built-in adapters call
 * their providers with, bounded by an {@link UpstreamTimeouts}. They are
 * always the JDK's {@link HttpClient}, whatever other HTTP client is on
 * the classpath, so a limit means the same in the gateway and in an
 * application that embeds the starter.
 *
 * <ul>
 *   <li>{@code connect} bounds opening the connection.</li>
 *   <li>{@code response} bounds a blocking call from the moment it is
 *       sent until its body has been read.</li>
 *   <li>{@code firstChunk} bounds a streamed call until the first bytes
 *       of its body arrive; {@code streamIdle} bounds every silence
 *       after that.</li>
 * </ul>
 *
 * A call that runs into a limit is cancelled, which closes its
 * connection, and fails with a timeout that
 * {@link UpstreamFailures#classify} reports as {@code 504 provider_timeout}
 * (a connection that could not be opened in time is
 * {@code 502 provider_unreachable}).
 *
 * <p>HTTP/1.1 is used for every call, as before these limits existed:
 * cancelling a call then closes its connection outright.
 */
public final class UpstreamHttp {

    /**
     * One client per connect limit, shared by every adapter: a client owns
     * a selector thread and a connection pool, and adapters are rebuilt on
     * every routing reload and for every stored credential.
     */
    private static final ConcurrentMap<Duration, HttpClient> CLIENTS = new ConcurrentHashMap<>();

    private final UpstreamTimeouts timeouts;
    private final HttpClient client;

    private UpstreamHttp(UpstreamTimeouts timeouts) {
        this.timeouts = timeouts;
        this.client = CLIENTS.computeIfAbsent(timeouts.connect(), connect -> HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connect)
                .build());
    }

    public static UpstreamHttp of(UpstreamTimeouts timeouts) {
        return new UpstreamHttp(timeouts);
    }

    /** A new builder for blocking calls; each adapter configures its own copy. */
    public RestClient.Builder rest() {
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(client);
        requests.setReadTimeout(timeouts.response());
        return RestClient.builder()
                .requestFactory(requests)
                .requestInterceptor(reportingAStalledBodyAsATimeout(timeouts.response()));
    }

    /** A new builder for streamed calls; each adapter configures its own copy. */
    public WebClient.Builder web() {
        return WebClient.builder()
                .clientConnector(new CancellableJdkConnector(client))
                .filter(cuttingASilentStream(timeouts.firstChunk(), timeouts.streamIdle()));
    }

    HttpClient client() {
        return client;
    }

    /**
     * The request factory's limit covers the whole call. When it runs out
     * before the response has started, the factory reports a timeout
     * itself; when it runs out while the body is being read, it closes
     * the body, and the reader sees only "closed". That is named a
     * timeout here so it is not mistaken for a lost connection.
     */
    private static ClientHttpRequestInterceptor reportingAStalledBodyAsATimeout(Duration limit) {
        return (request, body, execution) -> {
            long startedNanos = System.nanoTime();
            ClientHttpResponse response = execution.execute(request, body);
            return new ClientHttpResponse() {
                @Override
                public HttpStatusCode getStatusCode() throws IOException {
                    return response.getStatusCode();
                }

                @Override
                public String getStatusText() throws IOException {
                    return response.getStatusText();
                }

                @Override
                public HttpHeaders getHeaders() {
                    return response.getHeaders();
                }

                @Override
                public InputStream getBody() throws IOException {
                    return new TimedBody(response.getBody(), startedNanos, limit);
                }

                @Override
                public void close() {
                    response.close();
                }
            };
        };
    }

    private static final class TimedBody extends FilterInputStream {
        private final long startedNanos;
        private final Duration limit;

        private TimedBody(InputStream body, long startedNanos, Duration limit) {
            super(body);
            this.startedNanos = startedNanos;
            this.limit = limit;
        }

        @Override
        public int read() throws IOException {
            try {
                return super.read();
            } catch (IOException e) {
                throw timeoutIfOverTheLimit(e);
            }
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            try {
                return super.read(buffer, offset, length);
            } catch (IOException e) {
                throw timeoutIfOverTheLimit(e);
            }
        }

        private IOException timeoutIfOverTheLimit(IOException failure) {
            if (System.nanoTime() - startedNanos < limit.toNanos()) {
                return failure;
            }
            HttpTimeoutException timeout = new HttpTimeoutException("the response was not complete within " + limit);
            timeout.initCause(failure);
            return timeout;
        }
    }

    /**
     * Counts bytes, not parsed chunks: a provider that sends keep-alive
     * comments is alive. The time to the first byte includes connecting
     * and waiting for the response headers.
     */
    private static ExchangeFilterFunction cuttingASilentStream(Duration firstChunk, Duration idle) {
        return (request, next) -> Mono.defer(() -> {
            long startedNanos = System.nanoTime();
            return next.exchange(request)
                    .timeout(firstChunk, Mono.error(() -> new TimeoutException("no response within " + firstChunk)))
                    .map(response -> response.mutate()
                            .body(bytes -> bytes.timeout(
                                    Mono.delay(remaining(firstChunk, startedNanos)),
                                    ignored -> Mono.delay(idle),
                                    reactor.core.publisher.Flux.error(() -> new TimeoutException(
                                            "the stream was silent for longer than its limit (first chunk " + firstChunk + ", idle " + idle + ")"))))
                            .build());
        });
    }

    private static Duration remaining(Duration limit, long startedNanos) {
        Duration left = limit.minusNanos(System.nanoTime() - startedNanos);
        return left.isNegative() || left.isZero() ? Duration.ofMillis(1) : left;
    }
}
