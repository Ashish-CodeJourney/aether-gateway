package com.aether.gateway.cache;

import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.CacheMatching;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Every text means the same here, so only the parameters of a request can keep a semantic match from being served. */
class SemanticParameterMatchingTest {

    private static final CacheMatching SEMANTIC = new CacheMatching.Semantic(0.5);

    private final CacheAdapter cache = new CacheAdapter(new NoRedis(), new RowsInMemory(), ManagedEmbeddingModel.ready(text -> new float[] {1}));

    static Stream<GenerationOptions> parameters() {
        return Stream.of(
                GenerationOptions.NONE.withFrequencyPenalty(0.5),
                GenerationOptions.NONE.withPresencePenalty(0.5),
                GenerationOptions.NONE.withLogitBias(Map.of("42", -100)));
    }

    @ParameterizedTest
    @MethodSource("parameters")
    void anAnswerIsOnlyServedForAParaphraseWithTheSameParameters(GenerationOptions options) {
        cache.store("ns", asking("what is the capital of france?").withOptions(options), "{}", Duration.ofMinutes(1), SEMANTIC);
        ChatCompletionRequest paraphrase = asking("tell me the capital of france");

        assertThat(cache.lookup("ns", paraphrase.withOptions(options), SEMANTIC, false)).isInstanceOf(CacheDecision.SemanticHit.class);
        assertThat(cache.lookup("ns", paraphrase, SEMANTIC, false)).isInstanceOf(CacheDecision.Miss.class);
    }

    @Test
    void anAnswerWithoutParametersIsNotServedForARequestWithThem() {
        cache.store("ns", asking("what is the capital of france?"), "{}", Duration.ofMinutes(1), SEMANTIC);
        ChatCompletionRequest paraphrase = asking("tell me the capital of france");

        assertThat(cache.lookup("ns", paraphrase, SEMANTIC, false)).isInstanceOf(CacheDecision.SemanticHit.class);
        assertThat(parameters().map(options -> cache.lookup("ns", paraphrase.withOptions(options), SEMANTIC, false)))
                .allMatch(CacheDecision.Miss.class::isInstance);
    }

    @Test
    void aStrictParaphraseIsNotServedAnAnswerGeneratedWithOtherParameters() {
        GenerationOptions strict = GenerationOptions.NONE.withStrict(true);
        cache.store("ns", asking("what is the capital of france?").withOptions(strict).withTemperature(0.1), "{}", Duration.ofMinutes(1), SEMANTIC);
        ChatCompletionRequest paraphrase = asking("tell me the capital of france").withOptions(strict);

        assertThat(cache.lookup("ns", paraphrase.withTemperature(0.1), SEMANTIC, false)).isInstanceOf(CacheDecision.SemanticHit.class);
        assertThat(cache.lookup("ns", paraphrase.withOptions(strict.withSeed(7L).withTopK(3)), SEMANTIC, false))
                .isInstanceOf(CacheDecision.Miss.class);
    }

    private static ChatCompletionRequest asking(String question) {
        return new ChatCompletionRequest("mock", List.of(new ChatMessage("user", question)), false);
    }

    private static final class NoRedis extends RedisExactMatchStore {
        NoRedis() {
            super(null);
        }

        @Override
        public Optional<String> get(String namespace, String exactHash) {
            return Optional.empty();
        }

        @Override
        public void put(String namespace, String exactHash, String responseBodyJson, Duration ttl) {
        }
    }

    private static final class RowsInMemory extends PgVectorCacheStore {
        private final List<CacheEntryRow> rows = new ArrayList<>();

        RowsInMemory() {
            super(null);
        }

        @Override
        public Optional<CacheEntryRow> findByExactHash(String namespace, String exactHash) {
            return Optional.empty();
        }

        @Override
        public List<CacheEntryRow> findNearest(String namespace, float[] embedding, int limit) {
            return rows;
        }

        @Override
        public String insert(String namespace, String exactHash, float[] embedding, String canonicalPrompt, String responseBodyJson,
                           String model, String entityFingerprint, Instant expiresAt) {
            rows.add(new CacheEntryRow(exactHash, canonicalPrompt, responseBodyJson, entityFingerprint, 1.0, expiresAt));
            return exactHash;
        }
    }
}
