package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.context.CallerContext;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.providers.azure.AzureCredential;
import com.aether.gateway.providers.azure.AzureOpenAiAdapter;
import com.aether.gateway.providers.azure.AzureOpenAiSettings;
import com.aether.gateway.providers.bedrock.BedrockAdapter;
import com.aether.gateway.providers.bedrock.BedrockConverseAdapter;
import com.aether.gateway.providers.bedrock.BedrockSettings;
import com.aether.gateway.providers.vertex.VertexAdapter;
import com.aether.gateway.providers.vertex.VertexPublisher;
import com.aether.gateway.providers.vertex.VertexSettings;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The HTTP call of a stream belongs to the trace of the request it is
 * made for, for every provider type, also for the ones that fetch a
 * credential on another thread first; and so does that fetch.
 */
class CallerContextOfUpstreamCallsTest {

    private final List<String> seen = new CopyOnWriteArrayList<>();

    @AfterEach
    void erase() {
        NoteOnTheThread.erase();
    }

    private void note(String where) {
        seen.add(where + " " + NoteOnTheThread.current());
    }

    private WebClient.Builder watchedClient() {
        return UpstreamHttp.of(com.aether.gateway.core.domain.timeout.UpstreamTimeouts.DEFAULTS).web().filter((request, next) -> {
            note("call");
            return next.exchange(request);
        });
    }

    private void stream(ProviderAdapter adapter) {
        NoteOnTheThread.write("request-1");
        JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(
                        new ChatCompletionRequest("test-model", List.of(new ChatMessage("user", "hi")), true)))
                .onErrorResume(whateverTheStubAnswered -> Flux.empty())
                .blockLast(Duration.ofSeconds(20));
    }

    @TestFactory
    Stream<DynamicTest> theCallOfEveryProviderTypeIsMadeInTheContextOfItsCaller() {
        return UpstreamFailureFixtures.all().stream().map(fixture -> DynamicTest.dynamicTest(fixture.type(), () -> {
            seen.clear();
            try (MockWebServer server = new MockWebServer()) {
                server.enqueue(new MockResponse().setResponseCode(503));
                server.start();

                stream(fixture.adapter("http://127.0.0.1:" + server.getPort(), RestClient.builder(), watchedClient()));
            }
            assertThat(seen).containsExactly("call request-1");
        }));
    }

    @TestFactory
    Stream<DynamicTest> aThreadThatSubscribesForAnotherCallerKeepsNothingOfThatCaller() {
        return UpstreamFailureFixtures.all().stream().map(fixture -> DynamicTest.dynamicTest(fixture.type(), () -> {
            seen.clear();
            try (MockWebServer server = new MockWebServer()) {
                server.enqueue(new MockResponse().setHeader("Content-Type", fixture.wire().contentType())
                        .setBody(new Buffer().write(fixture.wire().chunk())));
                server.start();
                ProviderAdapter adapter = fixture.adapter("http://127.0.0.1:" + server.getPort(), RestClient.builder(), watchedClient());
                NoteOnTheThread.write("request-1");
                CallerContext caller = CallerContext.capture();
                NoteOnTheThread.write("the thread's own");

                Long chunks = JdkFlowAdapter.flowPublisherToFlux(caller.around(adapter.invokeStreaming(
                                new ChatCompletionRequest("test-model", List.of(new ChatMessage("user", "hi")), true))))
                        .onErrorResume(theStubSaidNoLastWord -> Flux.empty())
                        .count().block(Duration.ofSeconds(20));

                assertThat(chunks).isPositive();
            }
            assertThat(seen).containsExactly("call request-1");
            assertThat(NoteOnTheThread.current()).isEqualTo("the thread's own");
        }));
    }

    private Map<String, ProviderAdapter> withCredentialsFrom(Supplier<String> source, String url) {
        BedrockSettings aws = new BedrockSettings("p", url, "us-east-1", () -> Optional.of(new AwsCredentials(source.get(), "secret", null)), 100);
        AzureCredential entra = headers -> headers.setBearerAuth(source.get());
        return Map.of(
                "bedrock", new BedrockAdapter(aws, Clock.systemUTC(), RestClient.builder(), watchedClient()),
                "bedrock-converse", new BedrockConverseAdapter(aws, Clock.systemUTC(), RestClient.builder(), watchedClient()),
                "vertex, anthropic", new VertexAdapter(new VertexSettings("p", url, "project", "region", 100, VertexPublisher.ANTHROPIC),
                        source::get, RestClient.builder(), watchedClient()),
                "vertex, google", new VertexAdapter(new VertexSettings("p", url, "project", "region", 100, VertexPublisher.GOOGLE),
                        source::get, RestClient.builder(), watchedClient()),
                "azure-openai", new AzureOpenAiAdapter(new AzureOpenAiSettings("p", url, null, Map.of()), entra, RestClient.builder(), watchedClient()));
    }

    @TestFactory
    Stream<DynamicTest> aCredentialFetchedForAStreamIsFetchedInTheContextOfItsCaller() throws IOException {
        return withCredentialsFrom(() -> "unused", "http://127.0.0.1:1").keySet().stream().sorted().map(type -> DynamicTest.dynamicTest(type, () -> {
            seen.clear();
            try (MockWebServer server = new MockWebServer()) {
                server.enqueue(new MockResponse().setResponseCode(503));
                server.start();

                stream(withCredentialsFrom(() -> {
                    note("fetch");
                    return "credential";
                }, "http://127.0.0.1:" + server.getPort()).get(type));
            }
            assertThat(seen).containsExactly("fetch request-1", "call request-1");
        }));
    }
}
