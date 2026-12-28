package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.UpstreamFailureFixtures.Fixture;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** What a provider type's adapter puts on the wire for a request, seen by a stub server in the provider's place; null for nothing. */
final class WireCapture {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private WireCapture() {
    }

    static JsonNode chat(Fixture fixture, ChatCompletionRequest request) {
        return capture(fixture, adapter -> adapter.invoke(request));
    }

    static JsonNode stream(Fixture fixture, ChatCompletionRequest request) {
        return capture(fixture, adapter -> JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(request))
                .onErrorResume(e -> Flux.empty()).blockLast(Duration.ofSeconds(10)));
    }

    static ProviderAdapter adapter(Fixture fixture, String baseUrl) {
        return fixture.adapter(baseUrl, RestClient.builder(), WebClient.builder());
    }

    /** Every value in {@code body} by its path, with a list or an object of plain values as one value. */
    static TreeMap<String, String> leaves(JsonNode body) {
        TreeMap<String, String> leaves = new TreeMap<>();
        collect("", body, leaves);
        return leaves;
    }

    private static void collect(String path, JsonNode node, TreeMap<String, String> leaves) {
        boolean plain = !node.isObject() || (!node.isEmpty() && node.valueStream().allMatch(JsonNode::isNumber) && path.endsWith("bias"));
        if (plain) {
            leaves.put(path, node.toString());
            return;
        }
        node.propertyStream().forEach(field -> collect(path.isEmpty() ? field.getKey() : path + "." + field.getKey(), field.getValue(), leaves));
    }

    private interface Caller {
        void call(ProviderAdapter adapter);
    }

    /** One server and one adapter for each fixture, kept for the whole test run: starting them is most of the cost of a call. */
    private record Upstream(MockWebServer server, ProviderAdapter adapter) {

        static Upstream of(Fixture fixture) {
            MockWebServer server = new MockWebServer();
            server.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    return new MockResponse().setResponseCode(400);
                }
            });
            String url = server.url("/").toString();
            return new Upstream(server, WireCapture.adapter(fixture, url.substring(0, url.length() - 1)));
        }

        RecordedRequest next(long timeoutMillis) {
            try {
                return server.takeRequest(timeoutMillis, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    private static final Map<String, Upstream> UPSTREAMS = new ConcurrentHashMap<>();

    private static synchronized JsonNode capture(Fixture fixture, Caller caller) {
        Upstream upstream = UPSTREAMS.computeIfAbsent(fixture.type(), type -> Upstream.of(fixture));
        while (upstream.next(0) != null) {
            // left over from an earlier call
        }
        caller.call(upstream.adapter());
        // The server queues a request before it answers it, and the call has returned.
        RecordedRequest received = upstream.next(0);
        return received == null ? null : JSON.readTree(received.getBody().readUtf8());
    }
}
