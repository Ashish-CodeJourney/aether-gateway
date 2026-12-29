package com.aether.gateway.router.credentials;

import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.ParameterizedTest;
import reactor.core.publisher.Flux;
import reactor.adapter.JdkFlowAdapter;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestAttribution;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.port.ProviderAdapter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BringYourOwnKeyProviderAdapterTest {

    private static ChatCompletionRequest requestFrom(String apiKeyId) {
        return new ChatCompletionRequest("m", List.of(new ChatMessage("user", "hi")), false)
                .withAttribution(RequestAttribution.NONE.forApiKey(apiKeyId));
    }

    private record KeyedAdapter(String providerName, String apiKey, List<String> keysUsed) implements ProviderAdapter {
        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            keysUsed.add(apiKey);
            return null;
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            keysUsed.add(apiKey);
            return reactor.adapter.JdkFlowAdapter.publisherToFlowPublisher(reactor.core.publisher.Flux.empty());
        }

        @Override
        public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
            return Set.of(apiKey.equals("sk-team-a") ? RequestParameter.SEED : RequestParameter.TOP_K);
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            keysUsed.add(apiKey);
            return null;
        }

        @Override
        public Optional<com.aether.gateway.core.port.BatchCapability> batches() {
            keysUsed.add(apiKey);
            return Optional.empty();
        }
    }

    private final List<String> keysUsed = new ArrayList<>();
    private final Map<String, String> secrets = new java.util.HashMap<>(Map.of("team-a-openai", "sk-team-a"));
    private final Map<String, String> mapping = Map.of("key-a", "team-a-openai", "key-gone", "deleted-credential");

    private BringYourOwnKeyProviderAdapter adapter() {
        return new BringYourOwnKeyProviderAdapter(new KeyedAdapter("openai-main", "sk-gateway", keysUsed),
                (apiKeyId, provider) -> "openai-main".equals(provider) ? Optional.ofNullable(mapping.get(apiKeyId)) : Optional.empty(),
                name -> Optional.ofNullable(secrets.get(name)),
                key -> new KeyedAdapter("openai-main", key, keysUsed));
    }

    @Test
    void aKeyWithAMappingCallsUpstreamWithItsOwnProviderKey() {
        BringYourOwnKeyProviderAdapter adapter = adapter();

        adapter.invoke(requestFrom("key-a"));
        adapter.invokeStreaming(requestFrom("key-a"));
        adapter.embed(new EmbeddingRequest("m", List.of("x"), null).forApiKey("key-a"));

        assertThat(adapter.providerName()).isEqualTo("openai-main");
        assertThat(keysUsed).containsExactly("sk-team-a", "sk-team-a", "sk-team-a");
    }

    @Test
    void whatIsIgnoredIsAskedOfTheAdapterThatWouldMakeTheCall() {
        assertThat(adapter().ignoredParameters(requestFrom("key-a"))).containsExactly(RequestParameter.SEED);
        assertThat(adapter().ignoredParameters(requestFrom("key-b"))).containsExactly(RequestParameter.TOP_K);
        assertThat(new CredentialsMissingProviderAdapter("p").ignoredParameters(requestFrom(null).withOptions(
                GenerationOptions.NONE.withFrequencyPenalty(1.0)))).isEmpty();
    }

    @Test
    void aKeyWithoutAMappingAndAnAnonymousCallUseTheProvidersOwnKey() {
        BringYourOwnKeyProviderAdapter adapter = adapter();

        adapter.invoke(requestFrom("key-b"));
        adapter.invoke(requestFrom(null));
        adapter.embed(new EmbeddingRequest("m", List.of("x"), null));

        assertThat(keysUsed).containsExactly("sk-gateway", "sk-gateway", "sk-gateway");
    }

    @Test
    void rotatingTheMappedCredentialAppliesOnTheNextCall() {
        BringYourOwnKeyProviderAdapter adapter = adapter();
        adapter.invoke(requestFrom("key-a"));

        secrets.put("team-a-openai", "sk-team-a-rotated");
        adapter.invoke(requestFrom("key-a"));

        assertThat(keysUsed).containsExactly("sk-team-a", "sk-team-a-rotated");
    }

    @Test
    void aMappingToAMissingCredentialFailsTheCallRatherThanSilentlyUsingTheGatewaysKey() {
        assertThatThrownBy(() -> adapter().invoke(requestFrom("key-gone")))
                .isInstanceOf(ProviderCredentialUnavailableException.class)
                .hasMessageNotContaining("sk-");
        assertThat(keysUsed).isEmpty();
    }

    @Test
    void batchesForAMappedKeyAreSubmittedWithItsOwnProviderKey() {
        BringYourOwnKeyProviderAdapter adapter = adapter();

        adapter.batches("key-a");
        adapter.batches("key-b");
        adapter.batches(null);

        assertThat(keysUsed).containsExactly("sk-team-a", "sk-gateway", "sk-gateway");
    }

    @Test
    void batchesForAKeyMappedToAMissingCredentialAreRefused() {
        assertThatThrownBy(() -> adapter().batches("key-gone")).isInstanceOf(ProviderCredentialUnavailableException.class);
        assertThat(keysUsed).isEmpty();
    }

    @Test
    void saysWhichCallersUseAKeyOfTheirOwn() {
        BringYourOwnKeyProviderAdapter adapter = adapter();

        assertThat(adapter.usesKeyOfCaller("key-a")).isTrue();
        assertThat(adapter.usesKeyOfCaller("key-b")).isFalse();
        assertThat(adapter.usesKeyOfCaller(null)).isFalse();
    }

    enum Call { CHAT, STREAM, EMBEDDINGS }

    /** Always refuses its key, or always answers. */
    private record Answering(boolean refuses) implements ProviderAdapter {

        private static final UpstreamFailure REFUSED = UpstreamFailure.httpStatus(401, "no");

        @Override
        public String providerName() {
            return "p";
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return refuses ? REFUSED.asProviderError() : new ProviderResponse.Completion(null);
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher(refuses
                    ? Flux.error(REFUSED.asStreamException())
                    : Flux.just(new ProviderResponse.StreamChunk("s", 0, "hi", true)));
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            return refuses ? REFUSED.asEmbeddingFailure() : new EmbeddingOutcome.Success(null);
        }
    }

    /** Whether a refused key was reported as the gateway's own, which is retryable; empty when the call was answered. */
    private static Optional<Boolean> refusedAsTheGateways(ProviderAdapter adapter, Call call) {
        return switch (call) {
            case CHAT -> adapter.invoke(requestFrom("key-a")) instanceof ProviderResponse.ProviderError error
                    ? Optional.of(error.retryable()) : Optional.empty();
            case STREAM -> {
                try {
                    JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(requestFrom("key-a"))).blockLast();
                    yield Optional.empty();
                } catch (ProviderStreamException failure) {
                    yield Optional.of(failure.retryable());
                }
            }
            case EMBEDDINGS -> adapter.embed(new EmbeddingRequest("m", List.of("x"), null).forApiKey("key-a")) instanceof EmbeddingOutcome.Failure failure
                    ? Optional.of(failure.error().retryable()) : Optional.empty();
        };
    }

    private static Supplier<Optional<String>> unavailable() {
        return () -> {
            throw new IllegalStateException("the database is down");
        };
    }

    /** What the lookup says the first time and every time after. */
    private static ProviderAdapter whoseMappingChanges(ProviderAdapter gateways, ProviderAdapter callers,
                                                       Supplier<Optional<String>> first, Supplier<Optional<String>> afterwards) {
        AtomicInteger lookups = new AtomicInteger();
        return new BringYourOwnKeyProviderAdapter(gateways,
                (apiKeyId, provider) -> (lookups.getAndIncrement() == 0 ? first : afterwards).get(),
                name -> Optional.of("sk-team-a"), key -> callers);
    }

    @ParameterizedTest
    @EnumSource
    void aKeyOfTheCallersThatWasRefusedIsTheCallersEvenWhenItsMappingIsRemovedDuringTheCall(Call call) {
        ProviderAdapter adapter = whoseMappingChanges(new Answering(false), new Answering(true),
                () -> Optional.of("team-a-openai"), Optional::empty);

        assertThat(refusedAsTheGateways(adapter, call)).contains(false);
    }

    @ParameterizedTest
    @EnumSource
    void aKeyOfTheGatewaysThatWasRefusedIsTheGatewaysEvenWhenAMappingIsAddedDuringTheCall(Call call) {
        ProviderAdapter adapter = whoseMappingChanges(new Answering(true), new Answering(false),
                Optional::empty, () -> Optional.of("team-a-openai"));

        assertThat(refusedAsTheGateways(adapter, call)).contains(true);
    }

    @ParameterizedTest
    @EnumSource
    void aRequestTheProviderAnsweredDoesNotFailBecauseTheMappingCannotBeReadAgain(Call call) {
        ProviderAdapter adapter = whoseMappingChanges(new Answering(false), new Answering(false),
                () -> Optional.of("team-a-openai"), unavailable());

        assertThat(refusedAsTheGateways(adapter, call)).isEmpty();
    }
}
