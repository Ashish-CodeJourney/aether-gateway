package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.Usage;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Gemini's format may give the finish reason in a response without usage.
 * The text in that response is the reader's at once, whatever follows it.
 */
class GeminiFinishWithoutUsageTest {

    private static final String FIRST = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"a\"}],\"role\":\"model\"},\"index\":0}],"
            + "\"usageMetadata\":{\"promptTokenCount\":8,\"candidatesTokenCount\":1,\"totalTokenCount\":9}}";
    private static final String FINISH =
            "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"LASTTEXT\"}],\"role\":\"model\"},\"finishReason\":\"STOP\",\"index\":0}]}";

    private final MockWebServer server = new MockWebServer();

    @AfterEach
    void stop() throws IOException {
        server.close();
    }

    private static MockResponse endingWell(String... events) {
        return new MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: " + String.join("\n\ndata: ", events) + "\n\n");
    }

    private static MockResponse promisingMore(SocketPolicy policy, String... events) {
        MockResponse response = endingWell(events);
        return response.setHeader("Content-Length", response.getBody().size() + 1_000).setSocketPolicy(policy);
    }

    private Flux<StreamChunk> stream(String type, MockResponse response) {
        server.enqueue(response);
        String url = "http://localhost:" + server.getPort();
        var adapter = UpstreamFailureFixtures.all().stream().filter(fixture -> fixture.type().equals(type)).findFirst().orElseThrow()
                .adapter(url, RestClient.builder(), WebClient.builder());
        return JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(
                new ChatCompletionRequest(UpstreamFailureFixtures.MODEL, List.of(new ChatMessage("user", "hello")), true)));
    }

    private static String textOf(List<StreamChunk> chunks) {
        return String.join("", chunks.stream().map(StreamChunk::deltaContent).toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"gemini", UpstreamFailureFixtures.VERTEX_GOOGLE})
    void theTextArrivesAtOnceWhenTheConnectionStaysOpen(String type) {
        List<StreamChunk> chunks = stream(type, promisingMore(SocketPolicy.KEEP_OPEN, FIRST, FINISH))
                .takeUntil(chunk -> chunk.deltaContent().equals("LASTTEXT")).collectList().block(Duration.ofSeconds(20));

        assertThat(textOf(chunks)).isEqualTo("aLASTTEXT");
    }

    @ParameterizedTest
    @ValueSource(strings = {"gemini", UpstreamFailureFixtures.VERTEX_GOOGLE})
    void theTextAloneArrivesAtOnceToo(String type) {
        StreamChunk first = stream(type, promisingMore(SocketPolicy.KEEP_OPEN, FINISH)).blockFirst(Duration.ofSeconds(20));

        assertThat(first.deltaContent()).isEqualTo("LASTTEXT");
    }

    @ParameterizedTest
    @ValueSource(strings = {"gemini", UpstreamFailureFixtures.VERTEX_GOOGLE})
    void theWholeAnswerArrivesBeforeTheFailureThatFollowsIt(String type) {
        List<MockResponse> failing = List.of(
                promisingMore(SocketPolicy.DISCONNECT_AT_END, FIRST, FINISH),
                endingWell(FIRST, FINISH, "{\"candidates\":[{"),
                endingWell(FIRST, FINISH, "{\"error\":{\"code\":500,\"message\":\"it broke\",\"status\":\"INTERNAL\"}}"),
                endingWell(FIRST, FINISH, "{\"promptFeedback\":{\"blockReason\":\"PROHIBITED_CONTENT\"}}"));

        assertThat(failing).allSatisfy(response -> {
            List<StreamChunk> chunks = new ArrayList<>();

            assertThatThrownBy(() -> stream(type, response).doOnNext(chunks::add).blockLast(Duration.ofSeconds(20)))
                    .isInstanceOf(ProviderStreamException.class);

            assertThat(textOf(chunks)).isEqualTo("aLASTTEXT");
            assertThat(chunks).filteredOn(StreamChunk::last).containsExactly(chunks.getLast());
            assertThat(chunks.getLast().finishReason()).isEqualTo("stop");
            assertThat(chunks.getLast().usage()).isEqualTo(Usage.of(8, 1));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"gemini", UpstreamFailureFixtures.VERTEX_GOOGLE})
    void anAnswerInOneResponseArrivesBeforeTheConnectionIsLost(String type) {
        List<StreamChunk> chunks = new ArrayList<>();

        assertThatThrownBy(() -> stream(type, promisingMore(SocketPolicy.DISCONNECT_AT_END, FINISH)).doOnNext(chunks::add).blockLast(Duration.ofSeconds(20)))
                .isInstanceOf(ProviderStreamException.class);

        assertThat(textOf(chunks)).isEqualTo("LASTTEXT");
    }
}
