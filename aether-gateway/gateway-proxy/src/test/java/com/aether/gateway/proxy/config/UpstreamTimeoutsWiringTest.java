package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.domain.provider.ProviderDefinition;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.proxy.AetherGatewayApplication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #193: the gateway bounds every upstream call, over HTTP and end
 * to end. The limits come from {@code aether.routing.timeouts.*} and the
 * {@code timeouts:} blocks of routing.yaml, reach every provider adapter
 * factory through its context exactly as they do in the Spring Boot
 * starter, and are enforced by the router whatever the adapter does.
 */
@SpringBootTest(
        classes = {AetherGatewayApplication.class, UpstreamTimeoutsWiringTest.HangingProviderType.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "aether.routing.config-path=src/test/resources/upstream-timeouts-routing.yaml",
                "aether.cost-model.config-path=../cost-model.yaml",
                "aether.admin.api-key=upstream-timeouts-admin-key",
                "aether.routing.timeouts.connect=2s",
                "aether.routing.timeouts.response=45s",
                "aether.routing.timeouts.first-chunk=20s",
                "aether.routing.timeouts.stream-idle=PT15S",
                "aether.routing.timeouts.request=90s",
        })
@ActiveProfiles("lite")
class UpstreamTimeoutsWiringTest {

    private static final Pattern RAW_KEY = Pattern.compile("\"raw_key\"\\s*:\\s*\"([^\"]+)\"");
    private static final Duration WELL_WITHIN_A_TEST = Duration.ofSeconds(10);

    /** A provider type whose adapter never returns until it is interrupted, and which records the limits it was built with. */
    static final class HangingType implements ProviderAdapterFactory {
        final Map<String, UpstreamTimeouts> builtWith = new ConcurrentHashMap<>();
        final AtomicInteger inFlight = new AtomicInteger();
        final AtomicInteger cancelled = new AtomicInteger();

        @Override
        public Optional<ProviderAdapter> create(ProviderDefinition provider, ProviderAdapterContext context) {
            if (!"hang-test".equals(provider.type())) {
                return Optional.empty();
            }
            builtWith.put(provider.name(), context.timeouts());
            return Optional.of(new ProviderAdapter() {
                @Override
                public String providerName() {
                    return provider.name();
                }

                @Override
                public ProviderResponse invoke(ChatCompletionRequest request) {
                    inFlight.incrementAndGet();
                    try {
                        new CountDownLatch(1).await();
                    } catch (InterruptedException interrupted) {
                        cancelled.incrementAndGet();
                    } finally {
                        inFlight.decrementAndGet();
                    }
                    throw new IllegalStateException("cancelled before any answer");
                }

                @Override
                public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                    return JdkFlowAdapter.publisherToFlowPublisher(Flux.<ProviderResponse.StreamChunk>never()
                            .doOnSubscribe(subscription -> inFlight.incrementAndGet())
                            .doOnCancel(() -> {
                                cancelled.incrementAndGet();
                                inFlight.decrementAndGet();
                            }));
                }
            });
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class HangingProviderType {

        @Bean
        HangingType hangingType() {
            return new HangingType();
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private HangingType hangingType;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void thePropertiesSetTheLimitsEveryFactoryIsHanded() {
        assertThat(hangingType.builtWith.get("hanging")).isEqualTo(new UpstreamTimeouts(
                Duration.ofSeconds(2), Duration.ofSeconds(45), Duration.ofSeconds(20), Duration.ofSeconds(15), Duration.ofSeconds(90)));
    }

    @Test
    void aProvidersOwnTimeoutsWinOverThePropertiesAndItsConnectionAllowsWhatItsLongestRouteAsksFor() {
        UpstreamTimeouts tuned = hangingType.builtWith.get("tuned");

        assertThat(tuned.connect()).isEqualTo(Duration.ofSeconds(1));
        assertThat(tuned.response()).isEqualTo(Duration.ofMinutes(10));
        assertThat(tuned.firstChunk()).isEqualTo(Duration.ofSeconds(20));
        assertThat(tuned.streamIdle()).isEqualTo(Duration.ofSeconds(15));
    }

    @Test
    void aProviderThatNeverAnswersIsCutAtItsRoutesLimitAndTheRequestIsServedByTheNextProvider() throws Exception {
        int cancelledBefore = hangingType.cancelled.get();

        HttpResponse<String> response = chat("fails-over", false, newApiKey()).get();

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("X-Aether-Provider")).contains("echo");
        assertThat(response.body()).contains("Echo: hello");
        await("the upstream call is cancelled", () -> hangingType.cancelled.get() > cancelledBefore);
    }

    @Test
    void aStreamThatNeverStartsIsCutAtItsRoutesLimitAndTheRequestIsServedByTheNextProvider() throws Exception {
        HttpResponse<String> response = chat("fails-over", true, newApiKey()).get();

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("Echo").contains("[DONE]");
    }

    @Test
    void aRequestNoProviderAnswersInTimeIsA504ProviderTimeoutNamingTheLimit() throws Exception {
        HttpResponse<String> response = chat("nobody-else", false, newApiKey()).get();

        assertThat(response.statusCode()).isEqualTo(504);
        assertThat(response.body()).contains("provider_timeout").contains("timeouts.request").contains("hanging");
    }

    @Test
    void aClientThatGoesAwayCancelsTheUpstreamCallItWasWaitingFor() throws Exception {
        String apiKey = newApiKey();
        int cancelledBefore = hangingType.cancelled.get();
        int inFlightBefore = hangingType.inFlight.get();

        CompletableFuture<HttpResponse<String>> waiting = chat("waits", false, apiKey);
        await("the provider is being called", () -> hangingType.inFlight.get() > inFlightBefore);
        waiting.cancel(true);

        await("the upstream call is cancelled", () -> hangingType.cancelled.get() > cancelledBefore);
        await("nothing is left waiting on the provider", () -> hangingType.inFlight.get() == inFlightBefore);
    }

    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + WELL_WITHIN_A_TEST.toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(condition.getAsBoolean()).as(what).isTrue();
    }

    private CompletableFuture<HttpResponse<String>> chat(String model, boolean stream, String apiKey) {
        String body = "{\"model\":\"" + model + "\",\"stream\":" + stream + ",\"messages\":[{\"role\":\"user\",\"content\":\"hello\"}]}";
        return http.sendAsync(request("/v1/chat/completions", body, "Authorization", "Bearer " + apiKey), HttpResponse.BodyHandlers.ofString());
    }

    private String newApiKey() throws Exception {
        HttpResponse<String> created = http.send(request("/admin/api-keys", "{\"name\":\"upstream-timeouts\",\"tags\":[]}",
                "X-Aether-Admin-Key", "upstream-timeouts-admin-key"), HttpResponse.BodyHandlers.ofString());
        assertThat(created.statusCode()).isEqualTo(201);
        Matcher matcher = RAW_KEY.matcher(created.body());
        assertThat(matcher.find()).as("raw_key in %s", created.body()).isTrue();
        return matcher.group(1);
    }

    private HttpRequest request(String path, String body, String headerName, String headerValue) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header(headerName, headerValue)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(30))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
    }
}
