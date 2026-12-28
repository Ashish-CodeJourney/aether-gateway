package com.aether.gateway.cache;

import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.CacheMatching;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * F4: real Postgres+pgvector, real Redis, and the real ONNX embedding
 * model end to end (no mocks for any of the three), per
 * TESTING-STRATEGY.md. Uses a lenient similarity threshold (0.5) for
 * the basic wiring assertions here; the actual tuned operating-point
 * threshold is chosen separately via the corpus sweep (task 12).
 */
class CacheAdapterIntegrationTest {

    private static PostgreSQLContainer<?> postgres;
    private static GenericContainer<?> redis;
    private static final CacheMatching SEMANTIC = new CacheMatching.Semantic(0.5);
    private static final CacheMatching EXACT_ONLY = new CacheMatching.ExactOnly();

    private static EmbeddingGenerator embeddingGenerator;
    private static EmbeddingGenerator refusingEmbeddingGenerator;
    private static JdbcClient jdbcClient;
    private static StringRedisTemplate redisTemplate;

    private CacheAdapter cacheAdapter;

    @BeforeAll
    static void startInfrastructure() throws Exception {
        postgres = new PostgreSQLContainer<>(
                DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("aether")
                .withUsername("postgres")
                .withPassword("postgres");
        postgres.start();

        DataSource dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Path migrationsDir = Path.of("../../db/migrations").toAbsolutePath().normalize();
        Flyway.configure()
                .dataSource(dataSource)
                .locations("filesystem:" + migrationsDir)
                .load()
                .migrate();
        jdbcClient = JdbcClient.create(dataSource);

        redis = new GenericContainer<>(DockerImageName.parse("redis:8")).withExposedPorts(6379);
        redis.start();
        var connectionFactory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(redis.getHost(), redis.getMappedPort(6379)));
        connectionFactory.afterPropertiesSet();
        redisTemplate = new StringRedisTemplate(connectionFactory);
        redisTemplate.afterPropertiesSet();

        // Deliberately NOT a fresh temp dir per run: the ONNX model is a
        // ~90MB one-time download, and reusing a stable local cache
        // directory across test runs avoids re-downloading it every
        // time, consistent with how EmbeddingGenerator behaves in
        // production (see its javadoc).
        Path cacheDir = Path.of(System.getProperty("java.io.tmpdir"), "aether-onnx-cache-test");
        Files.createDirectories(cacheDir);
        embeddingGenerator = new EmbeddingGenerator(cacheDir.toString());
        embeddingGenerator.warmUp();
        // An Error, not a RuntimeException, so the adapter's fail-open
        // catch cannot swallow it and disguise an embedding call as a Miss.
        refusingEmbeddingGenerator = new EmbeddingGenerator(cacheDir.toString()) {
            @Override
            public float[] embed(String text) {
                throw new AssertionError("exact-only caching must never compute an embedding");
            }
        };
    }

    @AfterAll
    static void stopInfrastructure() {
        postgres.stop();
        redis.stop();
    }

    @BeforeEach
    void freshAdapterPerTest() {
        cacheAdapter = new CacheAdapter(
                new RedisExactMatchStore(redisTemplate),
                new PgVectorCacheStore(jdbcClient),
                embeddingGenerator);
    }

    private CacheAdapter adapterThatCannotEmbed() {
        return new CacheAdapter(
                new RedisExactMatchStore(redisTemplate),
                new PgVectorCacheStore(jdbcClient),
                refusingEmbeddingGenerator);
    }

    @Test
    void exactOnlyCachingStoresAndServesAnIdenticalRequestWithoutEverComputingAnEmbedding() {
        String namespace = "ns-" + UUID.randomUUID();
        var request = requestFor("What's the capital of France?");
        var exactOnlyAdapter = adapterThatCannotEmbed();
        exactOnlyAdapter.store(namespace, request, "{\"answer\":\"Paris\"}", Duration.ofMinutes(10), EXACT_ONLY);

        CacheDecision decision = exactOnlyAdapter.lookup(namespace, request, EXACT_ONLY, false);

        assertThat(decision).isInstanceOf(CacheDecision.ExactHit.class);
        assertThat(((CacheDecision.ExactHit) decision).responseBodyJson()).isEqualTo("{\"answer\":\"Paris\"}");
    }

    @Test
    void anExactOnlyEntryIsDurableInPostgresNotJustRedis() {
        String namespace = "ns-" + UUID.randomUUID();
        var request = requestFor("How many moons does Mars have?");
        var exactOnlyAdapter = adapterThatCannotEmbed();
        exactOnlyAdapter.store(namespace, request, "{\"answer\":\"two\"}", Duration.ofMinutes(10), EXACT_ONLY);
        redisTemplate.getConnectionFactory().getConnection().serverCommands().flushAll();

        CacheDecision decision = exactOnlyAdapter.lookup(namespace, request, EXACT_ONLY, false);

        assertThat(decision).isInstanceOf(CacheDecision.ExactHit.class);
    }

    @Test
    void anExactOnlyMissNeverFallsThroughToSemanticSearch() {
        String namespace = "ns-" + UUID.randomUUID();
        cacheAdapter.store(namespace, requestFor("What's the capital of France?"), "{\"answer\":\"Paris\"}",
                Duration.ofMinutes(10), SEMANTIC);

        CacheDecision decision = adapterThatCannotEmbed()
                .lookup(namespace, requestFor("Can you tell me France's capital city?"), EXACT_ONLY, false);

        assertThat(decision).isInstanceOf(CacheDecision.Miss.class);
    }

    @Test
    void exactOnlyEntriesAreInvisibleToSemanticSearchWithoutBreakingItForOtherEntries() {
        String namespace = "ns-" + UUID.randomUUID();
        adapterThatCannotEmbed().store(namespace, requestFor("What's the capital of France?"), "{\"answer\":\"Paris\"}",
                Duration.ofMinutes(10), EXACT_ONLY);
        cacheAdapter.store(namespace, requestFor("How does photosynthesis work?"), "{\"answer\":\"sunlight\"}",
                Duration.ofMinutes(10), SEMANTIC);

        CacheDecision paraphraseOfExactOnlyEntry =
                cacheAdapter.lookup(namespace, requestFor("Can you tell me France's capital city?"), SEMANTIC, false);
        CacheDecision paraphraseOfSemanticEntry =
                cacheAdapter.lookup(namespace, requestFor("Can you explain the process of photosynthesis?"), SEMANTIC, false);

        assertThat(paraphraseOfExactOnlyEntry).isInstanceOf(CacheDecision.Miss.class);
        assertThat(paraphraseOfSemanticEntry).isInstanceOf(CacheDecision.SemanticHit.class);
    }

    /** A gateway whose first attempt to load the model failed, with the retry held back until {@code arrive} runs. */
    private static ManagedEmbeddingModel modelThatArrivesLater(CountDownLatch arrive) {
        AtomicInteger attempts = new AtomicInteger();
        return ManagedEmbeddingModel.start(
                new EmbeddingModelSettings(
                        true, false, Optional.empty(), Optional.empty(), Path.of("unused"), Duration.ofMillis(10)),
                () -> {
                    if (attempts.getAndIncrement() == 0) {
                        throw new IOException("Could not download the model: HTTP 503");
                    }
                    arrive.await();
                    return embeddingGenerator;
                });
    }

    private CacheAdapter adapterOver(ManagedEmbeddingModel model) {
        return new CacheAdapter(new RedisExactMatchStore(redisTemplate), new PgVectorCacheStore(jdbcClient), model);
    }

    @Test
    void withoutTheModelASemanticRouteStillStoresAndServesAnIdenticalRequest() {
        String namespace = "ns-" + UUID.randomUUID();
        var request = requestFor("What's the capital of France?");
        try (ManagedEmbeddingModel model = modelThatArrivesLater(new CountDownLatch(1))) {
            CacheAdapter adapter = adapterOver(model);
            adapter.store(namespace, request, "{\"answer\":\"Paris\"}", Duration.ofMinutes(10), SEMANTIC);

            CacheDecision identical = adapter.lookup(namespace, request, SEMANTIC, false);
            CacheDecision paraphrase =
                    adapter.lookup(namespace, requestFor("Can you tell me France's capital city?"), SEMANTIC, false);

            assertThat(identical).isInstanceOf(CacheDecision.ExactHit.class);
            assertThat(((CacheDecision.ExactHit) identical).responseBodyJson()).isEqualTo("{\"answer\":\"Paris\"}");
            assertThat(paraphrase).isInstanceOf(CacheDecision.Miss.class);
        }
    }

    @Test
    void anEntryStoredWithoutTheModelSurvivesInPostgresAsAnExactMatchEntry() {
        String namespace = "ns-" + UUID.randomUUID();
        var request = requestFor("How many moons does Mars have?");
        try (ManagedEmbeddingModel model = modelThatArrivesLater(new CountDownLatch(1))) {
            CacheAdapter adapter = adapterOver(model);
            adapter.store(namespace, request, "{\"answer\":\"two\"}", Duration.ofMinutes(10), SEMANTIC);
            redisTemplate.getConnectionFactory().getConnection().serverCommands().flushAll();

            assertThat(adapter.lookup(namespace, request, SEMANTIC, false)).isInstanceOf(CacheDecision.ExactHit.class);
            assertThat(adapter.countEntries(namespace)).isEqualTo(1);
        }
    }

    @Test
    void whenTheModelArrivesSemanticMatchingTurnsOnForWhatIsStoredFromThenOn() throws InterruptedException {
        String namespace = "ns-" + UUID.randomUUID();
        CountDownLatch arrive = new CountDownLatch(1);
        try (ManagedEmbeddingModel model = modelThatArrivesLater(arrive)) {
            CacheAdapter adapter = adapterOver(model);
            adapter.store(namespace, requestFor("What's the capital of France?"), "{\"answer\":\"Paris\"}",
                    Duration.ofMinutes(10), SEMANTIC);

            arrive.countDown();
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (model.status().state() != ManagedEmbeddingModel.State.READY) {
                assertThat(System.nanoTime()).as("the model did not load within 10 s").isLessThan(deadline);
                Thread.sleep(10);
            }
            adapter.store(namespace, requestFor("How does photosynthesis work?"), "{\"answer\":\"sunlight\"}",
                    Duration.ofMinutes(10), SEMANTIC);

            CacheDecision storedAfter =
                    adapter.lookup(namespace, requestFor("Can you explain the process of photosynthesis?"), SEMANTIC, false);
            CacheDecision storedBefore =
                    adapter.lookup(namespace, requestFor("Can you tell me France's capital city?"), SEMANTIC, false);

            assertThat(storedAfter).isInstanceOf(CacheDecision.SemanticHit.class);
            assertThat(storedBefore)
                    .as("an entry stored without an embedding is only ever an exact match")
                    .isInstanceOf(CacheDecision.Miss.class);
        }
    }

    @Test
    void withTheSemanticCacheDisabledASemanticRouteCachesExactMatchesOnly() {
        String namespace = "ns-" + UUID.randomUUID();
        var request = requestFor("What's the capital of France?");
        CacheAdapter adapter = adapterOver(ManagedEmbeddingModel.disabled());
        adapter.store(namespace, request, "{\"answer\":\"Paris\"}", Duration.ofMinutes(10), SEMANTIC);

        assertThat(adapter.lookup(namespace, request, SEMANTIC, false)).isInstanceOf(CacheDecision.ExactHit.class);
        assertThat(adapter.lookup(namespace, requestFor("Can you tell me France's capital city?"), SEMANTIC, false))
                .isInstanceOf(CacheDecision.Miss.class);
    }

    private ChatCompletionRequest requestFor(String content) {
        return new ChatCompletionRequest("mock", List.of(new ChatMessage("user", content)), false);
    }

    @Test
    void anIdenticalRequestIsAnExactHitAfterBeingStored() {
        String namespace = "ns-" + UUID.randomUUID();
        var request = requestFor("What's the capital of France?");
        cacheAdapter.store(namespace, request, "{\"answer\":\"Paris\"}", Duration.ofMinutes(10), SEMANTIC);

        CacheDecision decision = cacheAdapter.lookup(namespace, request, SEMANTIC, false);

        assertThat(decision).isInstanceOf(CacheDecision.ExactHit.class);
        assertThat(((CacheDecision.ExactHit) decision).responseBodyJson()).isEqualTo("{\"answer\":\"Paris\"}");
    }

    @Test
    void aGenuineParaphraseIsASemanticHit() {
        String namespace = "ns-" + UUID.randomUUID();
        var seed = requestFor("What's the capital of France?");
        cacheAdapter.store(namespace, seed, "{\"answer\":\"Paris\"}", Duration.ofMinutes(10), SEMANTIC);

        var paraphrase = requestFor("Can you tell me France's capital city?");
        CacheDecision decision = cacheAdapter.lookup(namespace, paraphrase, SEMANTIC, false);

        assertThat(decision).isInstanceOf(CacheDecision.SemanticHit.class);
        var hit = (CacheDecision.SemanticHit) decision;
        // Postgres's JSONB column canonicalises the text it stores (it
        // may add or remove whitespace); this path reads back through
        // JSONB, unlike the exact-hit path above which reads through
        // Redis's raw string cache, so an exact byte-for-byte comparison
        // isn't the right assertion here. Whitespace-insensitive
        // comparison is sufficient to prove the right value round-tripped.
        assertThat(hit.responseBodyJson().replaceAll("\\s+", "")).isEqualTo("{\"answer\":\"Paris\"}");
        assertThat(hit.similarity()).isGreaterThanOrEqualTo(0.5);
    }

    @Test
    void aParaphraseAskedWithOtherPenaltiesOrBiasesIsNeverASemanticHit() {
        String namespace = "ns-" + UUID.randomUUID();
        var penalised = com.aether.gateway.core.domain.GenerationOptions.NONE.withFrequencyPenalty(0.5);
        cacheAdapter.store(namespace, requestFor("What's the capital of France?").withOptions(penalised), "{\"answer\":\"Paris\"}",
                Duration.ofMinutes(10), SEMANTIC);
        var paraphrase = requestFor("Can you tell me France's capital city?");

        assertThat(cacheAdapter.lookup(namespace, paraphrase, SEMANTIC, false)).isInstanceOf(CacheDecision.Miss.class);
        assertThat(cacheAdapter.lookup(namespace, paraphrase.withOptions(penalised.withFrequencyPenalty(1.0)), SEMANTIC, false))
                .isInstanceOf(CacheDecision.Miss.class);
        assertThat(cacheAdapter.lookup(namespace, paraphrase.withOptions(penalised), SEMANTIC, false))
                .isInstanceOf(CacheDecision.SemanticHit.class);
    }

    private ChatCompletionRequest templatedRequest(int version, String question) {
        return new ChatCompletionRequest("mock", List.of(
                new ChatMessage("system", "You are the Acme support assistant. Be concise, polite and accurate. " + question),
                new ChatMessage("user", question)), false)
                .withCacheTemplate(com.aether.gateway.core.domain.CacheTemplate.registered("support", version, java.util.Map.of("question", question)));
    }

    @Test
    void aTemplatedRequestMatchesSemanticallyOnItsVariablesOnly() {
        String namespace = "ns-" + UUID.randomUUID();
        cacheAdapter.store(namespace, templatedRequest(3, "What's the capital of France?"), "{\"answer\":\"Paris\"}", Duration.ofMinutes(10), SEMANTIC);

        CacheDecision decision = cacheAdapter.lookup(namespace, templatedRequest(3, "Can you tell me France's capital city?"), SEMANTIC, false);

        assertThat(decision).isInstanceOf(CacheDecision.SemanticHit.class);
    }

    @Test
    void aNewTemplateVersionNeverServesAnAnswerCachedUnderTheOldOne() {
        String namespace = "ns-" + UUID.randomUUID();
        cacheAdapter.store(namespace, templatedRequest(3, "What's the capital of France?"), "{\"answer\":\"Paris\"}", Duration.ofMinutes(10), SEMANTIC);

        assertThat(cacheAdapter.lookup(namespace, templatedRequest(4, "What's the capital of France?"), SEMANTIC, false))
                .isInstanceOf(CacheDecision.Miss.class);
        assertThat(cacheAdapter.lookup(namespace, templatedRequest(4, "Can you tell me France's capital city?"), SEMANTIC, false))
                .isInstanceOf(CacheDecision.Miss.class);
    }

    @Test
    void anUntemplatedRequestNeverSemanticallyMatchesATemplatedEntry() {
        String namespace = "ns-" + UUID.randomUUID();
        cacheAdapter.store(namespace, templatedRequest(3, "What's the capital of France?"), "{\"answer\":\"Paris\"}", Duration.ofMinutes(10), SEMANTIC);

        assertThat(cacheAdapter.lookup(namespace, requestFor("question: What's the capital of France?"), SEMANTIC, false))
                .isInstanceOf(CacheDecision.Miss.class);
    }

    private ChatCompletionRequest thinkingRequestFor(String content) {
        return new ChatCompletionRequest("mock", List.of(new ChatMessage("user", content)), false, null, List.of(), null,
                new com.aether.gateway.core.domain.ThinkingConfig(2048));
    }

    @Test
    void aThinkingRequestNeverGetsASemanticHitStoredByARequestWithoutThinking() {
        String namespace = "ns-" + UUID.randomUUID();
        cacheAdapter.store(namespace, requestFor("What's the capital of France?"), "{\"answer\":\"Paris\"}", Duration.ofMinutes(10), SEMANTIC);

        CacheDecision decision = cacheAdapter.lookup(namespace, thinkingRequestFor("Can you tell me France's capital city?"), SEMANTIC, false);

        assertThat(decision).isInstanceOf(CacheDecision.Miss.class);
    }

    @Test
    void aReplyStoredByAThinkingRequestIsNeverASemanticHitForARequestWithoutThinking() {
        String namespace = "ns-" + UUID.randomUUID();
        cacheAdapter.store(namespace, thinkingRequestFor("What's the capital of France?"), "{\"answer\":\"Paris\"}", Duration.ofMinutes(10), SEMANTIC);

        CacheDecision decision = cacheAdapter.lookup(namespace, requestFor("Can you tell me France's capital city?"), SEMANTIC, false);

        assertThat(decision).isInstanceOf(CacheDecision.Miss.class);
    }

    @Test
    void anIdenticalThinkingRequestIsStillAnExactHit() {
        String namespace = "ns-" + UUID.randomUUID();
        cacheAdapter.store(namespace, thinkingRequestFor("What's the capital of France?"), "{\"answer\":\"Paris\"}", Duration.ofMinutes(10), SEMANTIC);

        CacheDecision decision = cacheAdapter.lookup(namespace, thinkingRequestFor("What's the capital of France?"), SEMANTIC, false);

        assertThat(decision).isInstanceOf(CacheDecision.ExactHit.class);
    }

    @Test
    void anEntityMismatchIsRejectedByTheGuardEvenIfSimilarityWouldOtherwisePass() {
        String namespace = "ns-" + UUID.randomUUID();
        var seed = requestFor("What's the capital of France?");
        cacheAdapter.store(namespace, seed, "{\"answer\":\"Paris\"}", Duration.ofMinutes(10), SEMANTIC);

        var adversarial = requestFor("What's the capital of Germany?");
        CacheDecision decision = cacheAdapter.lookup(namespace, adversarial, SEMANTIC, false);

        assertThat(decision).as("entity guard must block this hit regardless of embedding similarity")
                .isNotInstanceOf(CacheDecision.SemanticHit.class)
                .isNotInstanceOf(CacheDecision.ExactHit.class);
    }

    @Test
    void cacheEntriesNeverCrossNamespaces() {
        String namespaceA = "tenant-a-" + UUID.randomUUID();
        String namespaceB = "tenant-b-" + UUID.randomUUID();
        var request = requestFor("Summarise this contract for me");
        cacheAdapter.store(namespaceA, request, "{\"answer\":\"summary\"}", Duration.ofMinutes(10), SEMANTIC);

        CacheDecision decisionForB = cacheAdapter.lookup(namespaceB, request, SEMANTIC, false);

        assertThat(decisionForB).isInstanceOf(CacheDecision.Miss.class);
    }

    @Test
    void bypassesWithoutEverTouchingTheStoreWhenTemperatureIsHigh() {
        String namespace = "ns-" + UUID.randomUUID();
        var highTempRequest = new ChatCompletionRequest(
                "mock", List.of(new ChatMessage("user", "surprise me")), false, 0.9, null);

        CacheDecision decision = cacheAdapter.lookup(namespace, highTempRequest, SEMANTIC, false);

        assertThat(decision).isInstanceOf(CacheDecision.Bypass.class);
        assertThat(((CacheDecision.Bypass) decision).reason()).isEqualTo("temperature_too_high");
    }

    @Test
    void unrelatedPromptsAreAMiss() {
        String namespace = "ns-" + UUID.randomUUID();
        var seed = requestFor("What's the capital of France?");
        cacheAdapter.store(namespace, seed, "{\"answer\":\"Paris\"}", Duration.ofMinutes(10), SEMANTIC);

        var unrelated = requestFor("What's a good recipe for banana bread?");
        CacheDecision decision = cacheAdapter.lookup(namespace, unrelated, SEMANTIC, false);

        assertThat(decision).isInstanceOf(CacheDecision.Miss.class);
    }

    @Test
    void failsOpenWhenTheStoreIsUnreachable() {
        var brokenConnectionFactory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("localhost", 1));
        brokenConnectionFactory.afterPropertiesSet();
        var brokenRedisTemplate = new StringRedisTemplate(brokenConnectionFactory);
        brokenRedisTemplate.afterPropertiesSet();
        var brokenAdapter = new CacheAdapter(
                new RedisExactMatchStore(brokenRedisTemplate),
                new PgVectorCacheStore(jdbcClient),
                embeddingGenerator);

        CacheDecision decision = brokenAdapter.lookup("ns-broken", requestFor("hello"), SEMANTIC, false);

        assertThat(decision).as("a store outage must fail open (Miss), never throw").isInstanceOf(CacheDecision.Miss.class);
        brokenConnectionFactory.destroy();
    }
}
