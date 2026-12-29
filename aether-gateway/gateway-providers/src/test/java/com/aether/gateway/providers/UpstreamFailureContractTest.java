package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.FailureClassifier;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.UpstreamFailureFixtures.Fixture;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.SocketPolicy;
import okio.Buffer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Signal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #187: one table of upstream failures, run against every built-in
 * provider type for chat, streaming and embeddings. Each case puts the
 * type's real adapter in front of a stub server that fails in one way
 * and records what the adapter reports: {@code retryable} (the router
 * moves on to the next provider), {@code terminal} (the error goes back
 * to the caller), or {@code raw} (an untyped exception escaped, which
 * the rule never allows).
 *
 * <p>The adapters' HTTP clients are the ones the gateway
 * builds for them ({@link UpstreamHttp}), so the rows where a provider
 * goes silent prove the limits the gateway really applies. Each of those
 * rows shortens only the limit it is about and leaves the others long.
 *
 * <p>A provider type added to {@link BuiltInProviderTypes} fails this
 * test until it has a fixture in {@link UpstreamFailureFixtures}.
 */
class UpstreamFailureContractTest {

    enum Call { CHAT, STREAM, EMBEDDINGS }

    private static final Set<Call> EVERY_CALL = EnumSet.allOf(Call.class);
    private static final Set<Call> NOT_STREAMED = EnumSet.of(Call.CHAT, Call.EMBEDDINGS);
    private static final Set<Call> NOT_EMBEDDINGS = EnumSet.of(Call.CHAT, Call.STREAM);
    private static final Set<Call> STREAMED = EnumSet.of(Call.STREAM);

    private static final String CONTENT_FILTER = "content filter: ";
    private static final String REFUSED_KEY = "the provider's own answer to a key it refuses";
    /** Stands in the table for the status a type's refusal is reported with, which is 401 unless it answers 403. */
    private static final String STATUS_OF_A_REFUSED_KEY = "KEY";
    private static final String NOT_APPLICABLE = "-";
    private static final String EMBEDDINGS_NOT_SUPPORTED = "not supported";
    private static final String EVERY_PROVIDER_TYPE = "every provider type";

    /**
     * The rule, the same for every provider type. Rows are upstream
     * failures, columns are the three calls. {@code retryable} means the
     * router retries and then fails over to the next provider;
     * {@code terminal} means the error is returned to the caller. A type
     * without an embeddings API answers "not supported" whatever the
     * embeddings column says.
     */
    private static final String EXPECTED = """
            == every provider type ==
            failure                                           | chat                                    | stream                                                | embeddings
            HTTP 408                                          | retryable 408 provider_error            | retryable 408 provider_error                          | retryable 408 provider_error
            HTTP 429                                          | retryable 429 provider_error            | retryable 429 provider_error                          | retryable 429 provider_error
            HTTP 500                                          | retryable 500 provider_error            | retryable 500 provider_error                          | retryable 500 provider_error
            HTTP 501                                          | retryable 501 provider_error            | retryable 501 provider_error                          | retryable 501 provider_error
            HTTP 502                                          | retryable 502 provider_error            | retryable 502 provider_error                          | retryable 502 provider_error
            HTTP 503                                          | retryable 503 provider_error            | retryable 503 provider_error                          | retryable 503 provider_error
            HTTP 504                                          | retryable 504 provider_error            | retryable 504 provider_error                          | retryable 504 provider_error
            HTTP 524                                          | retryable 524 provider_error            | retryable 524 provider_error                          | retryable 524 provider_error
            HTTP 529                                          | retryable 529 provider_error            | retryable 529 provider_error                          | retryable 529 provider_error
            HTTP 400                                          | terminal 400 provider_error             | terminal 400 provider_error                           | terminal 400 provider_error
            HTTP 401                                          | retryable 401 provider_auth_failed | retryable 401 provider_auth_failed | retryable 401 provider_auth_failed
            HTTP 403                                          | retryable 403 provider_auth_failed | retryable 403 provider_auth_failed | retryable 403 provider_auth_failed
            HTTP 404                                          | terminal 404 provider_error             | terminal 404 provider_error                           | terminal 404 provider_error
            HTTP 422                                          | terminal 422 provider_error             | terminal 422 provider_error                           | terminal 422 provider_error
            HTTP 520 | retryable 520 provider_error | retryable 520 provider_error | retryable 520 provider_error
            HTTP 521 | retryable 521 provider_error | retryable 521 provider_error | retryable 521 provider_error
            HTTP 522 | retryable 522 provider_error | retryable 522 provider_error | retryable 522 provider_error
            HTTP 523 | retryable 523 provider_error | retryable 523 provider_error | retryable 523 provider_error
            HTTP 525 | retryable 525 provider_error | retryable 525 provider_error | retryable 525 provider_error
            HTTP 526 | retryable 526 provider_error | retryable 526 provider_error | retryable 526 provider_error
            HTTP 527 | retryable 527 provider_error | retryable 527 provider_error | retryable 527 provider_error
            HTTP 530 | retryable 530 provider_error | retryable 530 provider_error | retryable 530 provider_error
            HTTP 418 | terminal 418 provider_error | terminal 418 provider_error | terminal 418 provider_error
            HTTP 499 | terminal 499 provider_error | terminal 499 provider_error | terminal 499 provider_error
            429 with Retry-After in seconds                   | retryable 429 provider_error, wait 20s | retryable 429 provider_error, wait 20s | retryable 429 provider_error, wait 20s
            429 with Retry-After as a date                    | retryable 429 provider_error, wait 3600s | retryable 429 provider_error, wait 3600s | retryable 429 provider_error, wait 3600s
            503 with Retry-After in seconds                   | retryable 503 provider_error, wait 20s | retryable 503 provider_error, wait 20s | retryable 503 provider_error, wait 20s
            529 with Retry-After in seconds                   | retryable 529 provider_error, wait 20s | retryable 529 provider_error, wait 20s | retryable 529 provider_error, wait 20s
            429 with retry-after-ms                           | retryable 429 provider_error, wait 20s | retryable 429 provider_error, wait 20s | retryable 429 provider_error, wait 20s
            429 with x-amz-retry-after                        | retryable 429 provider_error, wait 20s | retryable 429 provider_error, wait 20s | retryable 429 provider_error, wait 20s
            429 with X-RateLimit-Reset                        | retryable 429 provider_error, wait 3600s | retryable 429 provider_error, wait 3600s | retryable 429 provider_error, wait 3600s
            429 with RetryInfo in the body                    | retryable 429 provider_error, wait 20s | retryable 429 provider_error, wait 20s | retryable 429 provider_error, wait 20s
            429 with an unreadable Retry-After                | retryable 429 provider_error | retryable 429 provider_error | retryable 429 provider_error
            429 with a negative Retry-After                   | retryable 429 provider_error | retryable 429 provider_error | retryable 429 provider_error
            429 with a Retry-After of two days                | retryable 429 provider_error | retryable 429 provider_error | retryable 429 provider_error
            400 with Retry-After in seconds                   | terminal 400 provider_error | terminal 400 provider_error | terminal 400 provider_error
            403 with Retry-After in seconds                   | retryable 403 provider_auth_failed | retryable 403 provider_auth_failed | retryable 403 provider_auth_failed
            401 with Retry-After in seconds                   | retryable 401 provider_auth_failed | retryable 401 provider_auth_failed | retryable 401 provider_auth_failed
            the provider's own answer to a key it refuses     | retryable KEY provider_auth_failed | retryable KEY provider_auth_failed | retryable KEY provider_auth_failed
            the same answer inside an array                   | retryable KEY provider_auth_failed | retryable KEY provider_auth_failed | retryable KEY provider_auth_failed
            200 with the provider's own error object          | retryable 500 provider_error | - | retryable 500 provider_error
            connection refused                                | retryable 502 provider_unreachable      | retryable 502 provider_unreachable                    | retryable 502 provider_unreachable
            connection reset before the response              | retryable 502 provider_unreachable      | retryable 502 provider_unreachable                    | retryable 502 provider_unreachable
            connection attempt is never answered              | retryable 502 provider_unreachable      | retryable 502 provider_unreachable                    | retryable 502 provider_unreachable
            accepts the connection and never answers          | retryable 504 provider_timeout          | retryable 504 provider_timeout                        | retryable 504 provider_timeout
            sends the response headers and then stalls        | retryable 504 provider_timeout          | -                                                     | retryable 504 provider_timeout
            200 with an empty body                            | retryable 502 provider_invalid_response | retryable 502 provider_invalid_response               | retryable 502 provider_invalid_response
            200 with malformed JSON                           | retryable 502 provider_invalid_response | -                                                     | retryable 502 provider_invalid_response
            200 with JSON of an unexpected shape              | retryable 502 provider_invalid_response | -                                                     | retryable 502 provider_invalid_response
            stream: malformed first chunk                     | -                                       | retryable 502 provider_invalid_response               | -
            stream: malformed chunk after the first           | -                                       | 1 chunk, then retryable 502 provider_invalid_response | -
            stream: connection dropped before the first chunk | -                                       | retryable 502 provider_connection_lost                | -
            stream: connection dropped after the first chunk  | -                                       | 1 chunk, then retryable 502 provider_connection_lost  | -
            stream: stalls before the first chunk             | -                                       | retryable 504 provider_timeout                        | -
            stream: stalls after the first chunk              | -                                       | 1 chunk, then retryable 504 provider_timeout          | -
            stream: error object before the first chunk        | - | retryable 500 provider_error | -
            stream: error object after the first chunk         | - | 1 chunk, then retryable 500 provider_error | -
            stream: ends after the first chunk without saying it is complete | - | 1 chunk, then retryable 502 provider_connection_lost | -
            content filter: the answer is blocked              | terminal 400 content_filtered | terminal 400 content_filtered | -
            content filter: blocked after the first chunk      | - | 1 chunk, then terminal 400 content_filtered | -
            """;

    /** A stand-in for the provider, failing in one way, that the adapter under test is pointed at. */
    private interface Upstream extends AutoCloseable {

        String baseUrl();

        @Override
        void close() throws IOException;
    }

    private interface Scenario {
        Upstream start(Fixture fixture, Call call) throws IOException;
    }

    private interface Arrangement {
        void arrange(MockWebServer server, Fixture fixture, Call call);
    }

    /** {@code limit} is the one limit a silent-provider case shortens; null leaves every limit long. */
    private record FailureCase(String label, Set<Call> calls, UpstreamLimit limit, Scenario scenario) {

        static FailureCase status(int status) {
            return of("HTTP " + status, EVERY_CALL,
                    (server, fixture, call) -> server.enqueue(new MockResponse()
                            .setResponseCode(status)
                            .setHeader("Content-Type", "application/json")
                            .setBody("{\"error\":{\"message\":\"upstream said " + status + "\"}}")));
        }

        static FailureCase hinted(int status, String hint, UnaryOperator<MockResponse> withHint) {
            return of(status + " with " + hint, EVERY_CALL,
                    (server, fixture, call) -> server.enqueue(withHint.apply(new MockResponse()
                            .setResponseCode(status)
                            .setHeader("Content-Type", "application/json")
                            .setBody("{\"error\":{\"message\":\"upstream said " + status + "\"}}"))));
        }

        static FailureCase of(String label, Set<Call> calls, Arrangement arrangement) {
            return new FailureCase(label, calls, null, (fixture, call) -> {
                MockWebServer server = new MockWebServer();
                arrangement.arrange(server, fixture, call);
                server.start();
                String url = server.url("/").toString();
                return upstream(url.substring(0, url.length() - 1), server::close);
            });
        }

        static FailureCase silent(String label, Set<Call> calls, UpstreamLimit limit, SilentProvider provider) {
            return new FailureCase(label, calls, limit, (fixture, call) -> {
                StallingProvider stalling = provider.start(fixture, call);
                return upstream(stalling.baseUrl(), stalling::close);
            });
        }

        UpstreamTimeouts timeouts(Call call) {
            if (limit == null) {
                return PATIENT;
            }
            UpstreamLimit shortened = limit == UpstreamLimit.RESPONSE && call == Call.STREAM ? UpstreamLimit.FIRST_CHUNK : limit;
            return PATIENT.with(TimeoutOverrides.of(Map.of(shortened, SHORT)));
        }
    }

    private interface SilentProvider {
        StallingProvider start(Fixture fixture, Call call);
    }

    private interface Closing {
        void close() throws IOException;
    }

    private static Upstream upstream(String baseUrl, Closing closing) {
        return new Upstream() {
            @Override
            public String baseUrl() {
                return baseUrl;
            }

            @Override
            public void close() throws IOException {
                closing.close();
            }
        };
    }

    private static final Duration SHORT = Duration.ofMillis(300);
    private static final UpstreamTimeouts PATIENT = new UpstreamTimeouts(
            Duration.ofSeconds(15), Duration.ofSeconds(15), Duration.ofSeconds(15), Duration.ofSeconds(15), Duration.ofSeconds(15));

    private static Optional<UnansweredConnects> unansweredConnects;

    private static synchronized Optional<UnansweredConnects> unansweredConnects() {
        if (unansweredConnects == null) {
            unansweredConnects = UnansweredConnects.open();
        }
        return unansweredConnects;
    }

    @AfterAll
    static synchronized void releaseTheUnansweredConnects() {
        if (unansweredConnects != null) {
            unansweredConnects.ifPresent(UnansweredConnects::close);
            unansweredConnects = null;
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
            FailureCase.status(520),
            FailureCase.status(521),
            FailureCase.status(522),
            FailureCase.status(523),
            FailureCase.status(525),
            FailureCase.status(526),
            FailureCase.status(527),
            FailureCase.status(530),
            FailureCase.status(418),
            FailureCase.status(499),
            FailureCase.hinted(429, "Retry-After in seconds", response -> response.setHeader("Retry-After", "20")),
            FailureCase.hinted(429, "Retry-After as a date", response -> response.setHeader("Retry-After",
                    DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC).plusHours(1)))),
            FailureCase.hinted(503, "Retry-After in seconds", response -> response.setHeader("Retry-After", "20")),
            FailureCase.hinted(529, "Retry-After in seconds", response -> response.setHeader("Retry-After", "20")),
            FailureCase.hinted(429, "retry-after-ms", response -> response.setHeader("retry-after-ms", "20000")),
            FailureCase.hinted(429, "x-amz-retry-after", response -> response.setHeader("x-amz-retry-after", "20000")),
            FailureCase.hinted(429, "X-RateLimit-Reset", response -> response.setHeader("X-RateLimit-Reset",
                    String.valueOf(System.currentTimeMillis() + 3_600_000))),
            FailureCase.hinted(429, "RetryInfo in the body", response -> response.setBody("""
                    {"error":{"code":429,"message":"Resource exhausted","status":"RESOURCE_EXHAUSTED","details":[
                      {"@type":"type.googleapis.com/google.rpc.Help","links":[]},
                      {"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"20s"}]}}""")),
            FailureCase.hinted(429, "an unreadable Retry-After", response -> response.setHeader("Retry-After", "in a while")),
            FailureCase.hinted(429, "a negative Retry-After", response -> response.setHeader("Retry-After", "-20")),
            FailureCase.hinted(429, "a Retry-After of two days", response -> response.setHeader("Retry-After", "172800")),
            FailureCase.hinted(400, "Retry-After in seconds", response -> response.setHeader("Retry-After", "20")),
            FailureCase.hinted(403, "Retry-After in seconds", response -> response.setHeader("Retry-After", "5")),
            FailureCase.hinted(401, "Retry-After in seconds", response -> response.setHeader("Retry-After", "5")),
            FailureCase.of(REFUSED_KEY, EVERY_CALL, (server, fixture, call) -> server.enqueue(refusalOfTheKey(fixture))),
            FailureCase.of("the same answer inside an array", EVERY_CALL, (server, fixture, call) -> server.enqueue(
                    refusalOfTheKey(fixture).setBody("[" + fixture.refusedKey().body() + "]"))),
            FailureCase.of("200 with the provider's own error object", NOT_STREAMED,
                    (server, fixture, call) -> server.enqueue(ok(fixture, call).setBody(new Buffer().write(fixture.wire().errorAnswer())))),
            new FailureCase("connection refused", EVERY_CALL, null, (fixture, call) -> upstream("http://127.0.0.1:1", () -> { })),
            FailureCase.of("connection reset before the response", EVERY_CALL,
                    (server, fixture, call) -> server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))),
            new FailureCase("connection attempt is never answered", EVERY_CALL, UpstreamLimit.CONNECT, (fixture, call) -> {
                Assumptions.assumeTrue(unansweredConnects().isPresent(),
                        "this operating system refuses a connection to a full listen queue instead of leaving it unanswered");
                return upstream(unansweredConnects().orElseThrow().baseUrl(), () -> { });
            }),
            FailureCase.silent("accepts the connection and never answers", EVERY_CALL, UpstreamLimit.RESPONSE,
                    (fixture, call) -> StallingProvider.thatNeverAnswers()),
            FailureCase.silent("sends the response headers and then stalls", NOT_STREAMED, UpstreamLimit.RESPONSE,
                    (fixture, call) -> StallingProvider.thatStallsAfterTheHeaders("application/json")),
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
                            .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))),
            FailureCase.silent("stream: stalls before the first chunk", STREAMED, UpstreamLimit.FIRST_CHUNK,
                    (fixture, call) -> StallingProvider.thatStallsBeforeTheFirstChunk(fixture.wire().contentType())),
            FailureCase.silent("stream: stalls after the first chunk", STREAMED, UpstreamLimit.STREAM_IDLE,
                    (fixture, call) -> StallingProvider.thatStallsAfter(fixture.wire().contentType(), fixture.wire().chunk())),
            FailureCase.of("stream: error object before the first chunk", STREAMED,
                    (server, fixture, call) -> server.enqueue(stream(fixture, fixture.wire().errorChunk()))),
            FailureCase.of("stream: error object after the first chunk", STREAMED,
                    (server, fixture, call) -> server.enqueue(chunkThen(fixture, fixture.wire().errorChunk()))),
            FailureCase.of("stream: ends after the first chunk without saying it is complete", STREAMED,
                    (server, fixture, call) -> server.enqueue(stream(fixture, fixture.wire().chunk()))),
            FailureCase.of(CONTENT_FILTER + "the answer is blocked", NOT_EMBEDDINGS,
                    (server, fixture, call) -> server.enqueue(call == Call.STREAM
                            ? stream(fixture, fixture.wire().filteredEnding())
                            : ok(fixture, call).setBody(new Buffer().write(fixture.wire().filteredAnswer())))),
            FailureCase.of(CONTENT_FILTER + "blocked after the first chunk", STREAMED,
                    (server, fixture, call) -> server.enqueue(chunkThen(fixture, fixture.wire().filteredEnding()))));

    private static MockResponse refusalOfTheKey(Fixture fixture) {
        UpstreamFailureFixtures.RefusedKey refusal = fixture.refusedKey();
        MockResponse response = new MockResponse()
                .setResponseCode(refusal.status())
                .setHeader("Content-Type", "application/json")
                .setBody(refusal.body());
        refusal.headers().forEach(response::setHeader);
        return response;
    }

    /** What the provider wrote may quote the key; its name for the error is kept for the operator. */
    @TestFactory
    Stream<DynamicNode> whatAProviderSaysAboutAKeyItRefusesIsWithheldExceptItsNameForTheError() {
        FailureCase refusal = FAILURES.stream().filter(failure -> failure.label().equals(REFUSED_KEY)).findFirst().orElseThrow();
        return UpstreamFailureFixtures.all().stream().map(fixture -> DynamicTest.dynamicTest(fixture.type(), () -> {
            try (Upstream upstream = refusal.scenario().start(fixture, Call.CHAT)) {
                UpstreamHttp http = UpstreamHttp.of(PATIENT);
                var error = (ProviderResponse.ProviderError) fixture.adapter(upstream.baseUrl(), http.rest(), http.web()).invoke(request(false));

                assertThat(error.message()).isEqualTo(UpstreamFailure.credentialsRefused(fixture.refusedKey().reportedAs()).message());
                assertThat(error.providerCode()).isEqualTo(fixture.refusedKey().code());
            }
        }));
    }

    private static MockResponse chunkThen(Fixture fixture, byte[] ending) {
        return stream(fixture, fixture.wire().chunk(), ending).throttleBody(fixture.wire().chunk().length, 100, TimeUnit.MILLISECONDS);
    }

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

    @Test
    void theRowWhereAConnectionAttemptIsNeverAnsweredIsNotSkippedOnLinuxWhereCiRuns() {
        Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("linux"));

        assertThat(unansweredConnects()).isPresent();
    }

    @Test
    void theRuleIsOneTableForEveryProviderTypeWithNoPerProviderExceptions() {
        assertThat(parse(EXPECTED)).containsOnlyKeys(EVERY_PROVIDER_TYPE);
    }

    @TestFactory
    Stream<DynamicNode> everyProviderTypeClassifiesEachUpstreamFailureAsTheTableSays() {
        Map<String, Map<String, Map<Call, String>>> expected = parse(EXPECTED);
        return UpstreamFailureFixtures.all().stream().map(fixture -> DynamicContainer.dynamicContainer(fixture.type(),
                FAILURES.stream().filter(failure -> canHappen(fixture, failure)).flatMap(failure -> failure.calls().stream().map(call -> DynamicTest.dynamicTest(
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

    /** The one exception to "every row for every type", and it is about what a provider can say, not how the gateway reads it. */
    @Test
    void theOnlyTypesWithoutContentFilterRowsAreTheOnesWhoseApiHasNoSuchAnswer() {
        assertThat(UpstreamFailureFixtures.all().stream()
                .filter(fixture -> !FAILURES.stream().allMatch(failure -> canHappen(fixture, failure)))
                .map(Fixture::type))
                .containsExactlyInAnyOrderElementsOf(UpstreamFailureFixtures.WITHOUT_A_CONTENT_FILTER.keySet());
    }

    private static boolean canHappen(Fixture fixture, FailureCase failure) {
        return !failure.label().startsWith(CONTENT_FILTER) || !UpstreamFailureFixtures.WITHOUT_A_CONTENT_FILTER.containsKey(fixture.type());
    }

    private static String expectedCell(Map<String, Map<String, Map<Call, String>>> expected, Fixture fixture, FailureCase failure, Call call) {
        if (call == Call.EMBEDDINGS && !fixture.embeddings()) {
            return EMBEDDINGS_NOT_SUPPORTED;
        }
        Map<String, Map<Call, String>> rows = expected.getOrDefault(fixture.type(), expected.get(EVERY_PROVIDER_TYPE));
        assertThat(rows).as("a table section for provider type %s", fixture.type()).isNotNull();
        assertThat(rows).as("a row for '%s'", failure.label()).containsKey(failure.label());
        return rows.get(failure.label()).get(call)
                .replace(STATUS_OF_A_REFUSED_KEY, String.valueOf(fixture.refusedKey().reportedAs()));
    }

    private String observe(Fixture fixture, FailureCase failure, Call call) throws IOException {
        try (Upstream upstream = failure.scenario().start(fixture, call)) {
            UpstreamHttp http = UpstreamHttp.of(failure.timeouts(call));
            ProviderAdapter adapter = fixture.adapter(upstream.baseUrl(), http.rest(), http.web());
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
        return describe(error.retryable(), FailureClassifier.failsOver(error), error.httpStatus(), error.errorCode()) + describe(error.retryAfter());
    }

    private static String describe(Throwable failure) {
        return failure instanceof ProviderStreamException typed
                ? describe(typed.retryable(), FailureClassifier.failsOver(typed), typed.httpStatus(), typed.errorCode()) + describe(typed.retryAfter())
                : raw(failure);
    }

    /** To the next ten seconds, because a hint given as a moment is a little closer by the time it is read. */
    private static String describe(Optional<Duration> retryAfter) {
        return retryAfter.map(wait -> ", wait " + (wait.toMillis() + 9_999) / 10_000 * 10 + "s").orElse("");
    }

    /** The adapter's own flag has to say what the router will do, so nothing downstream is misled by it. */
    private static String describe(boolean flaggedRetryable, boolean routerFailsOver, int status, String code) {
        String decision = flaggedRetryable != routerFailsOver
                ? "flagged " + (flaggedRetryable ? "retryable" : "terminal") + " but the router " + (routerFailsOver ? "fails over" : "does not fail over") + " on "
                : flaggedRetryable ? "retryable " : "terminal ";
        return decision + status + " " + code;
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
                row.add(failure.calls().contains(call) && canHappen(fixture, failure) ? observeUnchecked(fixture, failure, call) : NOT_APPLICABLE);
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
