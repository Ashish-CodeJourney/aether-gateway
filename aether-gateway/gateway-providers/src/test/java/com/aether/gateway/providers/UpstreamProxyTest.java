package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import reactor.adapter.JdkFlowAdapter;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Calls to providers are made with the JDK's HTTP client, which asks the
 * JVM's default proxy selector where to send each one. So the standard
 * proxy system properties apply to every call, blocking or streamed:
 * {@code http.proxyHost} and {@code http.proxyPort},
 * {@code https.proxyHost} and {@code https.proxyPort}, and
 * {@code http.nonProxyHosts} for the hosts that are called directly.
 */
@Isolated("sets JVM-wide proxy properties")
class UpstreamProxyTest {

    private static final String COMPLETION = """
            {"id":"c1","object":"chat.completion","created":1,"model":"m1",
             "choices":[{"index":0,"message":{"role":"assistant","content":"through the proxy"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}""";

    private static final String STREAM = """
            data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"m1","choices":[{"index":0,"delta":{"content":"through the proxy"},"finish_reason":"stop"}]}

            data: [DONE]

            """;

    /** A forward proxy that answers every request itself and remembers the first line of each. */
    private static final class Proxy implements AutoCloseable {
        private final ServerSocket listener;
        private final List<String> requestLines = new CopyOnWriteArrayList<>();

        Proxy() {
            try {
                listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            Thread.ofVirtual().start(this::acceptForever);
        }

        int port() {
            return listener.getLocalPort();
        }

        private void acceptForever() {
            while (!listener.isClosed()) {
                try {
                    Socket connection = listener.accept();
                    Thread.ofVirtual().start(() -> serve(connection));
                } catch (IOException e) {
                    return;
                }
            }
        }

        private void serve(Socket connection) {
            try (connection) {
                String head = head(connection.getInputStream());
                String requestLine = head.lines().findFirst().orElse("");
                requestLines.add(requestLine);
                boolean streamed = head.toLowerCase().contains("accept: text/event-stream");
                String body = streamed ? STREAM : COMPLETION;
                OutputStream out = connection.getOutputStream();
                out.write(requestLine.startsWith("CONNECT")
                        ? ascii("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                        : ascii("HTTP/1.1 200 OK\r\nContent-Type: " + (streamed ? "text/event-stream" : "application/json")
                                + "\r\nContent-Length: " + ascii(body).length + "\r\nConnection: close\r\n\r\n" + body));
                out.flush();
            } catch (IOException ignored) {
                // the caller hung up
            }
        }

        private static String head(InputStream in) throws IOException {
            StringBuilder head = new StringBuilder();
            while (!head.toString().endsWith("\r\n\r\n")) {
                int next = in.read();
                if (next == -1) {
                    break;
                }
                head.append((char) next);
            }
            return head.toString();
        }

        private static byte[] ascii(String text) {
            return text.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public void close() throws IOException {
            listener.close();
        }
    }

    private static <T> T withSystemProperties(Map<String, String> properties, Supplier<T> call) {
        Map<String, String> before = new java.util.HashMap<>();
        properties.keySet().forEach(name -> before.put(name, System.getProperty(name)));
        properties.forEach(System::setProperty);
        try {
            return call.get();
        } finally {
            before.forEach((name, value) -> {
                if (value == null) {
                    System.clearProperty(name);
                } else {
                    System.setProperty(name, value);
                }
            });
        }
    }

    private static OpenAiCompatibleAdapter adapterFor(String baseUrl) {
        UpstreamHttp http = UpstreamHttp.of(UpstreamTimeouts.DEFAULTS);
        return new OpenAiCompatibleAdapter("p", baseUrl, "sk-test", http.rest(), http.web());
    }

    private static ChatCompletionRequest request(boolean stream) {
        return new ChatCompletionRequest("m1", List.of(new ChatMessage("user", "hello")), stream);
    }

    @Test
    void aBlockingCallGoesThroughTheProxyTheJvmIsToldToUse() throws IOException {
        try (Proxy proxy = new Proxy()) {
            ProviderResponse response = withSystemProperties(
                    Map.of("http.proxyHost", "127.0.0.1", "http.proxyPort", String.valueOf(proxy.port()), "http.nonProxyHosts", ""),
                    () -> adapterFor("http://provider.invalid/v1").invoke(request(false)));

            assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class,
                    completion -> assertThat(completion.response().choices().getFirst().message().content()).isEqualTo("through the proxy"));
            assertThat(proxy.requestLines).containsExactly("POST http://provider.invalid/v1/chat/completions HTTP/1.1");
        }
    }

    @Test
    void aStreamedCallGoesThroughTheProxyTheJvmIsToldToUse() throws IOException {
        try (Proxy proxy = new Proxy()) {
            List<String> contents = withSystemProperties(
                    Map.of("http.proxyHost", "127.0.0.1", "http.proxyPort", String.valueOf(proxy.port()), "http.nonProxyHosts", ""),
                    () -> JdkFlowAdapter.flowPublisherToFlux(adapterFor("http://provider.invalid/v1").invokeStreaming(request(true)))
                            .map(ProviderResponse.StreamChunk::deltaContent)
                            .collectList()
                            .block(Duration.ofSeconds(10)));

            assertThat(String.join("", contents)).isEqualTo("through the proxy");
            assertThat(proxy.requestLines).containsExactly("POST http://provider.invalid/v1/chat/completions HTTP/1.1");
        }
    }

    @Test
    void anHttpsCallAsksTheHttpsProxyForATunnel() throws IOException {
        try (Proxy proxy = new Proxy()) {
            ProviderResponse response = withSystemProperties(
                    Map.of("https.proxyHost", "127.0.0.1", "https.proxyPort", String.valueOf(proxy.port()), "http.nonProxyHosts", ""),
                    () -> adapterFor("https://provider.invalid/v1").invoke(request(false)));

            assertThat(response).isInstanceOf(ProviderResponse.ProviderError.class);
            assertThat(proxy.requestLines).containsExactly("CONNECT provider.invalid:443 HTTP/1.1");
        }
    }

    @Test
    void aHostNamedInNonProxyHostsIsCalledDirectly() throws IOException {
        try (Proxy proxy = new Proxy(); MockWebServer provider = new MockWebServer()) {
            provider.enqueue(new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json")
                    .setBody(COMPLETION.replace("through the proxy", "directly")));
            String url = provider.url("/v1").toString();

            ProviderResponse response = withSystemProperties(
                    Map.of("http.proxyHost", "127.0.0.1", "http.proxyPort", String.valueOf(proxy.port()),
                            "http.nonProxyHosts", provider.getHostName() + "|127.*|localhost"),
                    () -> adapterFor(url).invoke(request(false)));

            assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class,
                    completion -> assertThat(completion.response().choices().getFirst().message().content()).isEqualTo("directly"));
            assertThat(proxy.requestLines).isEmpty();
        }
    }
}
