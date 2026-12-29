package com.aether.gateway.providers;

import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The HTTP clients the built-in adapters call their providers with, bounded by an {@link UpstreamTimeouts}. They are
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
 *       after that. Only time in which the reader was waiting for bytes
 *       counts.</li>
 *   <li>{@code batchTransfer} takes the place of {@code response} for
 *       the calls of a batch, which move whole files: see
 *       {@link #forBatchTransfers}.</li>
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
 *
 * <p>The client is built without a proxy of its own, so it asks the
 * JVM's default {@link java.net.ProxySelector} where to send each call:
 * the standard system properties ({@code http.proxyHost},
 * {@code https.proxyHost}, {@code http.nonProxyHosts} and their ports)
 * apply to every call, blocking or streamed.
 */
public final class UpstreamHttp {

    private static final SharedClients CLIENTS = new SharedClients();

    private final UpstreamTimeouts timeouts;
    private final HttpClient client;

    private UpstreamHttp(UpstreamTimeouts timeouts) {
        this.timeouts = timeouts;
        this.client = CLIENTS.connectingWithin(timeouts.connect());
    }

    /**
     * One client per connect limit, shared by every adapter: a client owns
     * a selector thread and a connection pool, and adapters are rebuilt on
     * every routing reload and for every stored credential.
     *
     * <p>Only the adapters keep a client alive. An adapter is never told
     * that a reload has replaced it, and it may still have calls in
     * flight, so nobody could say when closing its client is safe. The
     * JDK can: once nothing refers to a client and its last call has
     * ended, it ends the client's thread and closes its connections. The
     * clients are therefore held here by weak references.
     */
    private static final class SharedClients {
        private final Map<Duration, WeakReference<HttpClient>> byConnectLimit = new HashMap<>();
        private final ReentrantLock lock = new ReentrantLock();

        HttpClient connectingWithin(Duration connect) {
            lock.lock();
            try {
                byConnectLimit.values().removeIf(client -> client.refersTo(null));
                WeakReference<HttpClient> shared = byConnectLimit.get(connect);
                HttpClient inUse = shared == null ? null : shared.get();
                if (inUse != null) {
                    return inUse;
                }
                HttpClient fresh = HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(connect)
                        .build();
                byConnectLimit.put(connect, new WeakReference<>(fresh));
                return fresh;
            } finally {
                lock.unlock();
            }
        }
    }

    public static UpstreamHttp of(UpstreamTimeouts timeouts) {
        return new UpstreamHttp(timeouts);
    }

    /** A new builder for blocking calls; each adapter configures its own copy. */
    public RestClient.Builder rest() {
        return RestClient.builder()
                .requestFactory(requestsWithin(timeouts.response()))
                .requestInterceptor(new Bounded(this, timeouts.response()));
    }

    /** A new builder for streamed calls; each adapter configures its own copy. */
    public WebClient.Builder web() {
        return WebClient.builder()
                .clientConnector(new CancellableJdkConnector(client, timeouts.firstChunk(), timeouts.streamIdle()));
    }

    /**
     * A copy of a builder that came from {@link #rest()}, with everything
     * an adapter has configured on it, whose calls are held to the limit
     * of a batch transfer in place of the limit of a response. A batch
     * uploads its input and downloads its results as whole files, which
     * takes far longer than one answer does. A builder that did not come
     * from {@link #rest()} carries no limits to exchange and is copied as
     * it is.
     */
    public static RestClient.Builder forBatchTransfers(RestClient.Builder builder) {
        RestClient.Builder copy = builder.clone();
        AtomicReference<UpstreamHttp> origin = new AtomicReference<>();
        copy.requestInterceptors(interceptors -> interceptors.replaceAll(interceptor -> {
            if (!(interceptor instanceof Bounded bounded)) {
                return interceptor;
            }
            origin.set(bounded.http());
            return new Bounded(bounded.http(), bounded.http().timeouts.batchTransfer());
        }));
        UpstreamHttp http = origin.get();
        return http == null ? copy : copy.requestFactory(http.requestsWithin(http.timeouts.batchTransfer()));
    }

    private JdkClientHttpRequestFactory requestsWithin(Duration limit) {
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(client);
        requests.setReadTimeout(limit);
        return requests;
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
     *
     * <p>It also marks a builder as one of {@code http}'s, which is how
     * {@link #forBatchTransfers} finds the limits to exchange.
     */
    private record Bounded(UpstreamHttp http, Duration limit) implements ClientHttpRequestInterceptor {

        @Override
        public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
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
        }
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
}
