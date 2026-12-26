package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.UpstreamFailureFixtures.Fixture;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.SocketPolicy;
import okio.Buffer;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Signal;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #187: one table of upstream failures, run against every built-in
 * provider type for chat, streaming and embeddings. Each case puts the
 * type's real adapter in front of a stub server that fails in one way
 * and records what the adapter reports: {@code retryable} (the router
 * moves on to the next provider), {@code terminal} (the error goes back
 * to the caller), or {@code raw} (an untyped exception escaped).
 *
 * <p>A provider type added to {@link BuiltInProviderTypes} fails this
 * test until it has a fixture in {@link UpstreamFailureFixtures}.
 */
class UpstreamFailureContractTest {

    enum Call { CHAT, STREAM, EMBEDDINGS }

    private static final Set<Call> EVERY_CALL = EnumSet.allOf(Call.class);
    private static final Set<Call> NOT_STREAMED = EnumSet.of(Call.CHAT, Call.EMBEDDINGS);
    private static final Set<Call> STREAMED = EnumSet.of(Call.STREAM);

    private static final String NOT_APPLICABLE = "-";
    private static final String EMBEDDINGS_NOT_SUPPORTED = "not supported";
    private static final String EVERY_PROVIDER_TYPE = "every provider type";

    /**
     * What each provider type does today, before the failure rule is
     * unified. Rows are upstream failures, columns are the three calls.
     * Provider types that behave identically share a section; the
     * embeddings column is not read for a type without an embeddings API.
     */
    private static final String EXPECTED = """
            == mock, openai, openai-compatible, openrouter, mistral, deepseek, xai, together, groq, cohere, azure-openai ==
            failure                                           | chat                               | stream                                    | embeddings
            HTTP 408                                          | terminal 408 provider_error        | terminal 408 provider_error               | terminal 408 provider_error
            HTTP 429                                          | retryable 429 provider_error       | retryable 429 provider_error              | retryable 429 provider_error
            HTTP 500                                          | terminal 500 provider_error        | retryable 500 provider_error              | terminal 500 provider_error
            HTTP 501                                          | terminal 501 provider_error        | retryable 501 provider_error              | terminal 501 provider_error
            HTTP 502                                          | terminal 502 provider_error        | retryable 502 provider_error              | terminal 502 provider_error
            HTTP 503                                          | retryable 503 provider_error       | retryable 503 provider_error              | retryable 503 provider_error
            HTTP 504                                          | retryable 504 provider_error       | retryable 504 provider_error              | retryable 504 provider_error
            HTTP 524                                          | terminal 524 provider_error        | retryable 524 provider_error              | terminal 524 provider_error
            HTTP 529                                          | terminal 529 provider_error        | retryable 529 provider_error              | terminal 529 provider_error
            HTTP 400                                          | terminal 400 provider_error        | terminal 400 provider_error               | terminal 400 provider_error
            HTTP 401                                          | terminal 401 provider_error        | terminal 401 provider_error               | terminal 401 provider_error
            HTTP 403                                          | terminal 403 provider_error        | terminal 403 provider_error               | terminal 403 provider_error
            HTTP 404                                          | terminal 404 provider_error        | terminal 404 provider_error               | terminal 404 provider_error
            HTTP 422                                          | terminal 422 provider_error        | terminal 422 provider_error               | terminal 422 provider_error
            connection refused                                | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | retryable 502 provider_unreachable
            connection reset before the response              | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | retryable 502 provider_unreachable
            read timeout                                      | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | retryable 502 provider_unreachable
            200 with an empty body                            | raw NullPointerException           | ok, no chunks                             | raw NullPointerException
            200 with malformed JSON                           | retryable 502 provider_unreachable | -                                         | retryable 502 provider_unreachable
            200 with JSON of an unexpected shape              | retryable 502 provider_unreachable | -                                         | raw NullPointerException
            stream: malformed first chunk                     | -                                  | raw StreamReadException                   | -
            stream: malformed chunk after the first           | -                                  | 1 chunk, then raw StreamReadException     | -
            stream: connection dropped before the first chunk | -                                  | terminal 200 provider_error               | -
            stream: connection dropped after the first chunk  | -                                  | 1 chunk, then terminal 200 provider_error | -

            == ollama ==
            failure                                           | chat                               | stream                                    | embeddings
            HTTP 408                                          | terminal 408 provider_error        | terminal 408 provider_error               | terminal 408 provider_error
            HTTP 429                                          | retryable 429 provider_error       | retryable 429 provider_error              | retryable 429 provider_error
            HTTP 500                                          | terminal 500 provider_error        | retryable 500 provider_error              | terminal 500 provider_error
            HTTP 501                                          | terminal 501 provider_error        | retryable 501 provider_error              | terminal 501 provider_error
            HTTP 502                                          | terminal 502 provider_error        | retryable 502 provider_error              | terminal 502 provider_error
            HTTP 503                                          | retryable 503 provider_error       | retryable 503 provider_error              | retryable 503 provider_error
            HTTP 504                                          | retryable 504 provider_error       | retryable 504 provider_error              | retryable 504 provider_error
            HTTP 524                                          | terminal 524 provider_error        | retryable 524 provider_error              | terminal 524 provider_error
            HTTP 529                                          | terminal 529 provider_error        | retryable 529 provider_error              | terminal 529 provider_error
            HTTP 400                                          | terminal 400 provider_error        | terminal 400 provider_error               | terminal 400 provider_error
            HTTP 401                                          | terminal 401 provider_error        | terminal 401 provider_error               | terminal 401 provider_error
            HTTP 403                                          | terminal 403 provider_error        | terminal 403 provider_error               | terminal 403 provider_error
            HTTP 404                                          | terminal 404 provider_error        | terminal 404 provider_error               | terminal 404 provider_error
            HTTP 422                                          | terminal 422 provider_error        | terminal 422 provider_error               | terminal 422 provider_error
            connection refused                                | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | retryable 502 provider_unreachable
            connection reset before the response              | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | retryable 502 provider_unreachable
            read timeout                                      | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | retryable 502 provider_unreachable
            200 with an empty body                            | raw NullPointerException           | ok, no chunks                             | raw NullPointerException
            200 with malformed JSON                           | retryable 502 provider_unreachable | -                                         | retryable 502 provider_unreachable
            200 with JSON of an unexpected shape              | retryable 502 provider_unreachable | -                                         | raw NullPointerException
            stream: malformed first chunk                     | -                                  | raw DecodingException                     | -
            stream: malformed chunk after the first           | -                                  | 1 chunk, then raw DecodingException       | -
            stream: connection dropped before the first chunk | -                                  | terminal 200 provider_error               | -
            stream: connection dropped after the first chunk  | -                                  | 1 chunk, then terminal 200 provider_error | -

            == gemini ==
            failure                                           | chat                               | stream                                    | embeddings
            HTTP 408                                          | terminal 408 provider_error        | terminal 408 provider_error               | terminal 408 provider_error
            HTTP 429                                          | retryable 429 provider_error       | retryable 429 provider_error              | retryable 429 provider_error
            HTTP 500                                          | terminal 500 provider_error        | retryable 500 provider_error              | terminal 500 provider_error
            HTTP 501                                          | terminal 501 provider_error        | retryable 501 provider_error              | terminal 501 provider_error
            HTTP 502                                          | terminal 502 provider_error        | retryable 502 provider_error              | terminal 502 provider_error
            HTTP 503                                          | retryable 503 provider_error       | retryable 503 provider_error              | retryable 503 provider_error
            HTTP 504                                          | retryable 504 provider_error       | retryable 504 provider_error              | retryable 504 provider_error
            HTTP 524                                          | terminal 524 provider_error        | retryable 524 provider_error              | terminal 524 provider_error
            HTTP 529                                          | terminal 529 provider_error        | retryable 529 provider_error              | terminal 529 provider_error
            HTTP 400                                          | terminal 400 provider_error        | terminal 400 provider_error               | terminal 400 provider_error
            HTTP 401                                          | terminal 401 provider_error        | terminal 401 provider_error               | terminal 401 provider_error
            HTTP 403                                          | terminal 403 provider_error        | terminal 403 provider_error               | terminal 403 provider_error
            HTTP 404                                          | terminal 404 provider_error        | terminal 404 provider_error               | terminal 404 provider_error
            HTTP 422                                          | terminal 422 provider_error        | terminal 422 provider_error               | terminal 422 provider_error
            connection refused                                | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | retryable 502 provider_unreachable
            connection reset before the response              | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | retryable 502 provider_unreachable
            read timeout                                      | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | retryable 502 provider_unreachable
            200 with an empty body                            | raw NullPointerException           | ok, no chunks                             | raw NullPointerException
            200 with malformed JSON                           | retryable 502 provider_unreachable | -                                         | retryable 502 provider_unreachable
            200 with JSON of an unexpected shape              | raw NullPointerException           | -                                         | raw NullPointerException
            stream: malformed first chunk                     | -                                  | raw StreamReadException                   | -
            stream: malformed chunk after the first           | -                                  | 1 chunk, then raw StreamReadException     | -
            stream: connection dropped before the first chunk | -                                  | terminal 200 provider_error               | -
            stream: connection dropped after the first chunk  | -                                  | 1 chunk, then terminal 200 provider_error | -

            == anthropic ==
            failure                                           | chat                               | stream                                    | embeddings
            HTTP 408                                          | terminal 408 provider_error        | terminal 408 provider_error               | not supported
            HTTP 429                                          | retryable 429 provider_error       | retryable 429 provider_error              | not supported
            HTTP 500                                          | retryable 500 provider_error       | retryable 500 provider_error              | not supported
            HTTP 501                                          | retryable 501 provider_error       | retryable 501 provider_error              | not supported
            HTTP 502                                          | retryable 502 provider_error       | retryable 502 provider_error              | not supported
            HTTP 503                                          | retryable 503 provider_error       | retryable 503 provider_error              | not supported
            HTTP 504                                          | retryable 504 provider_error       | retryable 504 provider_error              | not supported
            HTTP 524                                          | retryable 524 provider_error       | retryable 524 provider_error              | not supported
            HTTP 529                                          | retryable 529 provider_error       | retryable 529 provider_error              | not supported
            HTTP 400                                          | terminal 400 provider_error        | terminal 400 provider_error               | not supported
            HTTP 401                                          | terminal 401 provider_error        | terminal 401 provider_error               | not supported
            HTTP 403                                          | terminal 403 provider_error        | terminal 403 provider_error               | not supported
            HTTP 404                                          | terminal 404 provider_error        | terminal 404 provider_error               | not supported
            HTTP 422                                          | terminal 422 provider_error        | terminal 422 provider_error               | not supported
            connection refused                                | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | not supported
            connection reset before the response              | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | not supported
            read timeout                                      | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | not supported
            200 with an empty body                            | raw NullPointerException           | ok, no chunks                             | not supported
            200 with malformed JSON                           | retryable 502 provider_unreachable | -                                         | not supported
            200 with JSON of an unexpected shape              | ok                                 | -                                         | not supported
            stream: malformed first chunk                     | -                                  | raw StreamReadException                   | -
            stream: malformed chunk after the first           | -                                  | 1 chunk, then raw StreamReadException     | -
            stream: connection dropped before the first chunk | -                                  | terminal 200 provider_error               | -
            stream: connection dropped after the first chunk  | -                                  | 1 chunk, then terminal 200 provider_error | -

            == bedrock, bedrock-converse, vertex ==
            failure                                           | chat                               | stream                                    | embeddings
            HTTP 408                                          | terminal 408 provider_error        | terminal 408 provider_error               | not supported
            HTTP 429                                          | retryable 429 provider_error       | retryable 429 provider_error              | not supported
            HTTP 500                                          | retryable 500 provider_error       | retryable 500 provider_error              | not supported
            HTTP 501                                          | retryable 501 provider_error       | retryable 501 provider_error              | not supported
            HTTP 502                                          | retryable 502 provider_error       | retryable 502 provider_error              | not supported
            HTTP 503                                          | retryable 503 provider_error       | retryable 503 provider_error              | not supported
            HTTP 504                                          | retryable 504 provider_error       | retryable 504 provider_error              | not supported
            HTTP 524                                          | retryable 524 provider_error       | retryable 524 provider_error              | not supported
            HTTP 529                                          | retryable 529 provider_error       | retryable 529 provider_error              | not supported
            HTTP 400                                          | terminal 400 provider_error        | terminal 400 provider_error               | not supported
            HTTP 401                                          | terminal 401 provider_error        | terminal 401 provider_error               | not supported
            HTTP 403                                          | terminal 403 provider_error        | terminal 403 provider_error               | not supported
            HTTP 404                                          | terminal 404 provider_error        | terminal 404 provider_error               | not supported
            HTTP 422                                          | terminal 422 provider_error        | terminal 422 provider_error               | not supported
            connection refused                                | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | not supported
            connection reset before the response              | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | not supported
            read timeout                                      | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | not supported
            200 with an empty body                            | raw IllegalArgumentException       | ok, no chunks                             | not supported
            200 with malformed JSON                           | raw UnexpectedEndOfInputException  | -                                         | not supported
            200 with JSON of an unexpected shape              | ok                                 | -                                         | not supported
            stream: malformed first chunk                     | -                                  | raw StreamReadException                   | -
            stream: malformed chunk after the first           | -                                  | 1 chunk, then raw StreamReadException     | -
            stream: connection dropped before the first chunk | -                                  | terminal 200 provider_error               | -
            stream: connection dropped after the first chunk  | -                                  | 1 chunk, then terminal 200 provider_error | -

            == vertex (publisher: google) ==
            failure                                           | chat                               | stream                                    | embeddings
            HTTP 408                                          | terminal 408 provider_error        | terminal 408 provider_error               | not supported
            HTTP 429                                          | retryable 429 provider_error       | retryable 429 provider_error              | not supported
            HTTP 500                                          | terminal 500 provider_error        | retryable 500 provider_error              | not supported
            HTTP 501                                          | terminal 501 provider_error        | retryable 501 provider_error              | not supported
            HTTP 502                                          | terminal 502 provider_error        | retryable 502 provider_error              | not supported
            HTTP 503                                          | retryable 503 provider_error       | retryable 503 provider_error              | not supported
            HTTP 504                                          | retryable 504 provider_error       | retryable 504 provider_error              | not supported
            HTTP 524                                          | terminal 524 provider_error        | retryable 524 provider_error              | not supported
            HTTP 529                                          | terminal 529 provider_error        | retryable 529 provider_error              | not supported
            HTTP 400                                          | terminal 400 provider_error        | terminal 400 provider_error               | not supported
            HTTP 401                                          | terminal 401 provider_error        | terminal 401 provider_error               | not supported
            HTTP 403                                          | terminal 403 provider_error        | terminal 403 provider_error               | not supported
            HTTP 404                                          | terminal 404 provider_error        | terminal 404 provider_error               | not supported
            HTTP 422                                          | terminal 422 provider_error        | terminal 422 provider_error               | not supported
            connection refused                                | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | not supported
            connection reset before the response              | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | not supported
            read timeout                                      | retryable 502 provider_unreachable | retryable 502 provider_unreachable        | not supported
            200 with an empty body                            | raw IllegalArgumentException       | ok, no chunks                             | not supported
            200 with malformed JSON                           | raw UnexpectedEndOfInputException  | -                                         | not supported
            200 with JSON of an unexpected shape              | raw NullPointerException           | -                                         | not supported
            stream: malformed first chunk                     | -                                  | raw StreamReadException                   | -
            stream: malformed chunk after the first           | -                                  | 1 chunk, then raw StreamReadException     | -
            stream: connection dropped before the first chunk | -                                  | terminal 200 provider_error               | -
            stream: connection dropped after the first chunk  | -                                  | 1 chunk, then terminal 200 provider_error | -
            """;

    private interface Arrangement {
        void arrange(MockWebServer server, Fixture fixture, Call call);
    }

    private record FailureCase(String label, Set<Call> calls, boolean unreachable, boolean shortTimeout, Arrangement arrangement) {

        static FailureCase status(int status) {
            return new FailureCase("HTTP " + status, EVERY_CALL, false, false,
                    (server, fixture, call) -> server.enqueue(new MockResponse()
                            .setResponseCode(status)
                            .setHeader("Content-Type", "application/json")
                            .setBody("{\"error\":{\"message\":\"upstream said " + status + "\"}}")));
        }

        static FailureCase of(String label, Set<Call> calls, Arrangement arrangement) {
            return new FailureCase(label, calls, false, false, arrangement);
        }
    }

    private static final List<FailureCase> FAILURES = List.of(
            FailureCase.status(408),
            FailureCase.status(429),
            FailureCase.status(500),
            FailureCase.status(501),
            FailureCase.status(502),
            FailureCase.status(503),
            FailureCase.status(504),
            FailureCase.status(524),
            FailureCase.status(529),
            FailureCase.status(400),
            FailureCase.status(401),
            FailureCase.status(403),
            FailureCase.status(404),
            FailureCase.status(422),
            new FailureCase("connection refused", EVERY_CALL, true, false, (server, fixture, call) -> { }),
            FailureCase.of("connection reset before the response", EVERY_CALL,
                    (server, fixture, call) -> server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))),
            new FailureCase("read timeout", EVERY_CALL, false, true,
                    (server, fixture, call) -> server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))),
            FailureCase.of("200 with an empty body", EVERY_CALL,
                    (server, fixture, call) -> server.enqueue(ok(fixture, call))),
            FailureCase.of("200 with malformed JSON", NOT_STREAMED,
                    (server, fixture, call) -> server.enqueue(ok(fixture, call).setBody("{\"id\": \"truncated\", \"choices\": ["))),
            FailureCase.of("200 with JSON of an unexpected shape", NOT_STREAMED,
                    (server, fixture, call) -> server.enqueue(ok(fixture, call).setBody("{}"))),
            FailureCase.of("stream: malformed first chunk", STREAMED,
                    (server, fixture, call) -> server.enqueue(stream(fixture, fixture.wire().malformedChunk()))),
            // Throttled so the first chunk arrives in its own network read,
            // as it would from a provider that is generating tokens.
            FailureCase.of("stream: malformed chunk after the first", STREAMED,
                    (server, fixture, call) -> server.enqueue(stream(fixture, fixture.wire().chunk(), fixture.wire().malformedChunk())
                            .throttleBody(fixture.wire().chunk().length, 100, TimeUnit.MILLISECONDS))),
            // MockWebServer writes half the body and closes the socket: half
            // of one chunk is no chunk, half of three is one whole chunk.
            FailureCase.of("stream: connection dropped before the first chunk", STREAMED,
                    (server, fixture, call) -> server.enqueue(stream(fixture, fixture.wire().chunk())
                            .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))),
            FailureCase.of("stream: connection dropped after the first chunk", STREAMED,
                    (server, fixture, call) -> server.enqueue(stream(fixture, fixture.wire().chunk(), fixture.wire().chunk(), fixture.wire().chunk())
                            .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))));

    private static MockResponse ok(Fixture fixture, Call call) {
        return new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", call == Call.STREAM ? fixture.wire().contentType() : "application/json");
    }

    private static MockResponse stream(Fixture fixture, byte[]... chunks) {
        Buffer body = new Buffer();
        Arrays.stream(chunks).forEach(body::write);
        return ok(fixture, Call.STREAM).setBody(body);
    }

    private static final Duration PATIENT = Duration.ofSeconds(15);
    private static final Duration SHORT = Duration.ofMillis(400);

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private RestClient.Builder rest(Duration readTimeout) {
        var factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(readTimeout);
        return RestClient.builder().requestFactory(factory);
    }

    private WebClient.Builder web(Duration readTimeout) {
        var connector = new JdkClientHttpConnector(httpClient);
        connector.setReadTimeout(readTimeout);
        return WebClient.builder().clientConnector(connector);
    }

    @Test
    void everyBuiltInProviderTypeHasAFixtureOrADocumentedReasonItCannotBeStubbed() {
        Set<String> covered = Stream.concat(
                        UpstreamFailureFixtures.all().stream().map(Fixture::type).filter(BuiltInProviderTypes::contains),
                        UpstreamFailureFixtures.NOT_BEHIND_A_STUB.keySet().stream())
                .collect(Collectors.toCollection(TreeSet::new));

        assertThat(covered).containsExactlyElementsOf(BuiltInProviderTypes.sorted());
    }

    @Test
    void everyFixtureBuildsTheAdapterClassTheGatewayBuildsForThatType() {
        var builtIn = new BuiltInProviderAdapters(new BuiltInProviderAdapters.Settings(4096, 0));

        assertThat(UpstreamFailureFixtures.all()).allSatisfy(fixture -> {
            String type = BuiltInProviderTypes.contains(fixture.type()) ? fixture.type() : "vertex";
            ProviderAdapter wired = builtIn.create(BuiltInProviderAdaptersTest.Provider.ofType(type), BuiltInProviderAdaptersTest.CONTEXT).orElseThrow();
            ProviderAdapter underTest = fixture.adapter("http://127.0.0.1:1", RestClient.builder(), WebClient.builder());

            assertThat(underTest).isExactlyInstanceOf(wired.getClass()).isExactlyInstanceOf(fixture.adapterClass());
        });
    }

    @TestFactory
    Stream<DynamicNode> everyProviderTypeClassifiesEachUpstreamFailureAsTheTableSays() {
        Map<String, Map<String, Map<Call, String>>> expected = parse(EXPECTED);
        return UpstreamFailureFixtures.all().stream().map(fixture -> DynamicContainer.dynamicContainer(fixture.type(),
                FAILURES.stream().flatMap(failure -> failure.calls().stream().map(call -> DynamicTest.dynamicTest(
                        failure.label() + " / " + call.name().toLowerCase(),
                        () -> assertThat(observe(fixture, failure, call))
                                .as("%s, %s, %s", fixture.type(), failure.label(), call)
                                .isEqualTo(expectedCell(expected, fixture, failure, call)))))));
    }

    /**
     * Run with {@code PRINT_FAILURE_TABLE=true} in the environment to write
     * the table the adapters produce now to {@code build/upstream-failure-table.txt}.
     */
    @Test
    @EnabledIfEnvironmentVariable(named = "PRINT_FAILURE_TABLE", matches = "true")
    void writesTheTableTheAdaptersProduceNow() throws IOException {
        Files.writeString(Path.of("build", "upstream-failure-table.txt"), render());
    }

    private static String expectedCell(Map<String, Map<String, Map<Call, String>>> expected, Fixture fixture, FailureCase failure, Call call) {
        if (call == Call.EMBEDDINGS && !fixture.embeddings()) {
            return EMBEDDINGS_NOT_SUPPORTED;
        }
        Map<String, Map<Call, String>> rows = expected.getOrDefault(fixture.type(), expected.get(EVERY_PROVIDER_TYPE));
        assertThat(rows).as("a table section for provider type %s", fixture.type()).isNotNull();
        assertThat(rows).as("a row for '%s'", failure.label()).containsKey(failure.label());
        return rows.get(failure.label()).get(call);
    }

    private String observe(Fixture fixture, FailureCase failure, Call call) throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            failure.arrangement().arrange(server, fixture, call);
            server.start();
            String url = server.url("/").toString();
            String baseUrl = failure.unreachable() ? "http://127.0.0.1:1" : url.substring(0, url.length() - 1);
            Duration timeout = failure.shortTimeout() ? SHORT : PATIENT;
            ProviderAdapter adapter = fixture.adapter(baseUrl, rest(timeout), web(timeout));
            return switch (call) {
                case CHAT -> observeChat(adapter);
                case STREAM -> observeStream(adapter);
                case EMBEDDINGS -> observeEmbeddings(adapter);
            };
        }
    }

    private static String observeChat(ProviderAdapter adapter) {
        try {
            ProviderResponse response = adapter.invoke(request(false));
            return response instanceof ProviderResponse.ProviderError error ? describe(error) : "ok";
        } catch (RuntimeException e) {
            return raw(e);
        }
    }

    private static String observeEmbeddings(ProviderAdapter adapter) {
        try {
            EmbeddingOutcome outcome = adapter.embed(new EmbeddingRequest(UpstreamFailureFixtures.MODEL, List.of("hello"), null));
            if (!(outcome instanceof EmbeddingOutcome.Failure failure)) {
                return "ok";
            }
            return failure.isUnsupported() ? EMBEDDINGS_NOT_SUPPORTED : describe(failure.error());
        } catch (RuntimeException e) {
            return raw(e);
        }
    }

    private static String observeStream(ProviderAdapter adapter) {
        Flow.Publisher<ProviderResponse.StreamChunk> publisher;
        try {
            publisher = adapter.invokeStreaming(request(true));
        } catch (RuntimeException e) {
            return raw(e);
        }
        List<Signal<ProviderResponse.StreamChunk>> signals = JdkFlowAdapter.flowPublisherToFlux(publisher)
                .materialize()
                .collectList()
                .block(Duration.ofSeconds(30));
        long chunks = signals.stream().filter(Signal::isOnNext).count();
        Signal<ProviderResponse.StreamChunk> end = signals.get(signals.size() - 1);
        String ending = end.isOnError() ? describe(end.getThrowable()) : "ok";
        if (chunks == 0) {
            return end.isOnError() ? ending : "ok, no chunks";
        }
        return chunks + (chunks == 1 ? " chunk" : " chunks") + ", then " + ending;
    }

    private static ChatCompletionRequest request(boolean stream) {
        return new ChatCompletionRequest(UpstreamFailureFixtures.MODEL, List.of(new ChatMessage("user", "hello")), stream);
    }

    private static String describe(ProviderResponse.ProviderError error) {
        return (error.retryable() ? "retryable " : "terminal ") + error.httpStatus() + " " + error.errorCode();
    }

    private static String describe(Throwable failure) {
        return failure instanceof ProviderStreamException typed
                ? (typed.retryable() ? "retryable " : "terminal ") + typed.httpStatus() + " " + typed.errorCode()
                : raw(failure);
    }

    private static String raw(Throwable failure) {
        return "raw " + failure.getClass().getSimpleName();
    }

    private static Map<String, Map<String, Map<Call, String>>> parse(String table) {
        Map<String, Map<String, Map<Call, String>>> bySection = new LinkedHashMap<>();
        List<String> sectionTypes = List.of();
        for (String line : table.lines().map(String::strip).filter(text -> !text.isEmpty()).toList()) {
            if (line.startsWith("==")) {
                sectionTypes = Arrays.stream(line.replace("=", "").split(",")).map(String::strip).toList();
                sectionTypes.forEach(type -> bySection.put(type, new LinkedHashMap<>()));
                continue;
            }
            List<String> cells = Arrays.stream(line.split("\\|")).map(String::strip).toList();
            if (cells.get(0).equals("failure")) {
                continue;
            }
            Map<Call, String> row = Map.of(Call.CHAT, cells.get(1), Call.STREAM, cells.get(2), Call.EMBEDDINGS, cells.get(3));
            sectionTypes.forEach(type -> bySection.get(type).put(cells.get(0), row));
        }
        return bySection;
    }

    private String render() {
        Map<String, List<String>> typesByMatrix = new LinkedHashMap<>();
        for (Fixture fixture : UpstreamFailureFixtures.all()) {
            typesByMatrix.computeIfAbsent(matrix(fixture), ignored -> new ArrayList<>()).add(fixture.type());
        }
        return typesByMatrix.entrySet().stream()
                .map(section -> "== " + String.join(", ", section.getValue()) + " ==\n" + section.getKey())
                .collect(Collectors.joining("\n"));
    }

    private String matrix(Fixture fixture) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("failure", "chat", "stream", "embeddings"));
        for (FailureCase failure : FAILURES) {
            List<String> row = new ArrayList<>(List.of(failure.label()));
            for (Call call : Call.values()) {
                row.add(failure.calls().contains(call) ? observeUnchecked(fixture, failure, call) : NOT_APPLICABLE);
            }
            rows.add(row);
        }
        int[] widths = new int[4];
        rows.forEach(row -> {
            for (int column = 0; column < 4; column++) {
                widths[column] = Math.max(widths[column], row.get(column).length());
            }
        });
        return rows.stream()
                .map(row -> {
                    StringBuilder line = new StringBuilder();
                    for (int column = 0; column < 4; column++) {
                        line.append(column == 0 ? "" : " | ").append(String.format("%-" + widths[column] + "s", row.get(column)));
                    }
                    return line.toString().stripTrailing();
                })
                .collect(Collectors.joining("\n")) + "\n";
    }

    private String observeUnchecked(Fixture fixture, FailureCase failure, Call call) {
        try {
            return observe(fixture, failure, call);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
