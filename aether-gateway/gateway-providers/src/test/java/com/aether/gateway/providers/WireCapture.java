package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.UpstreamFailureFixtures.Fixture;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Duration;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/** What a provider type's adapter puts on the wire for a request, seen by a stub server in the provider's place. */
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

    private static JsonNode capture(Fixture fixture, Caller caller) {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(400));
            server.start();
            String url = server.url("/").toString();
            caller.call(adapter(fixture, url.substring(0, url.length() - 1)));
            RecordedRequest received = server.takeRequest(10, TimeUnit.SECONDS);
            if (received == null) {
                throw new AssertionError(fixture + " sent nothing upstream");
            }
            return JSON.readTree(received.getBody().readUtf8());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
