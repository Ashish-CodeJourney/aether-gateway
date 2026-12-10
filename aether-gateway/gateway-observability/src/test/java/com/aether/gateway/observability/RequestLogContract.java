package com.aether.gateway.observability;

import com.aether.gateway.core.domain.RequestLogCursor;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.SessionSummary;
import com.aether.gateway.core.domain.UsageAggregate;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.core.port.RequestLogQueryPort;
import com.aether.gateway.core.port.SessionQueryPort;
import com.aether.gateway.core.port.TierSavingsQueryPort;
import com.aether.gateway.core.port.AbArmStatsQueryPort;
import com.aether.gateway.core.domain.experiment.ArmStats;
import com.aether.gateway.core.domain.tiering.TierSavingsLedger.RouteSavings;
import com.aether.gateway.core.port.UsageQueryPort;
import org.assertj.core.api.recursive.comparison.RecursiveComparisonConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * F6.2 / F8.4: what every request log promises, whichever mode the
 * gateway runs in (ADR-010) - writing, reading the most recent entries
 * back, and aggregating usage. Characterised against Postgres in
 * integrationTest and run unchanged against the in-memory log. Writes
 * are fire-and-forget, so reads poll until the entries land.
 */
public abstract class RequestLogContract {

    public record RequestLogStore(RequestLogPort writer, RequestLogQueryPort query, UsageQueryPort usage, SessionQueryPort sessions,
                                  TierSavingsQueryPort tierSavings, AbArmStatsQueryPort abArms) {
    }

    /** A store with no entries in it. */
    protected abstract RequestLogStore emptyStore();

    /** An API key id the store will accept entries for. */
    protected abstract UUID registeredApiKeyId();

    private static final RecursiveComparisonConfiguration MONEY_BY_VALUE = RecursiveComparisonConfiguration.builder()
            .withComparatorForType(Comparator.<BigDecimal>naturalOrder(), BigDecimal.class)
            .build();
    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    private RequestLogStore store;

    @BeforeEach
    void startEmpty() {
        store = emptyStore();
    }

    private record Usage(String provider, String model, String route, Integer inputTokens, Integer outputTokens,
                         String costUsd, String savedUsd) {
    }

    private RequestLogEntry entry(UUID apiKeyId, Instant createdAt, Usage usage) {
        return new RequestLogEntry(
                UUID.randomUUID(), apiKeyId, null, usage.route(), usage.provider(), usage.model(),
                null, null, false, "MISS", null,
                usage.inputTokens(), usage.outputTokens(),
                usage.costUsd() == null ? null : new BigDecimal(usage.costUsd()),
                usage.savedUsd() == null ? null : new BigDecimal(usage.savedUsd()),
                10, 20, 1, List.of(), "OK", null, createdAt);
    }

    private RequestLogEntry entryAt(Instant createdAt) {
        return entry(registeredApiKeyId(), createdAt, new Usage("p", "m", "r", 1, 1, "0.000001", "0"));
    }

    private void logAndAwait(List<RequestLogEntry> entries) {
        entries.forEach(store.writer()::log);
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (store.query().recent(1000).size() < entries.size()) {
            assertThat(System.nanoTime()).as("entries were not readable within 5s").isLessThan(deadline);
            pause();
        }
    }

    private static void pause() {
        try {
            Thread.sleep(20);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aLoggedEntryIsReadBackWithEveryFieldIntact() {
        var logged = new RequestLogEntry(
                UUID.randomUUID(), registeredApiKeyId(), "trace-1", "mock", "mock-primary", "mock",
                UUID.randomUUID(), 3, true, "SEMANTIC_HIT", 0.5,
                12, 34, new BigDecimal("0.000123"), new BigDecimal("0.000045"),
                7, 89, 2, List.of("mock-primary", "mock-fallback"), "OK", null, NOW,
                "agent-run-1", List.of("search", "fetch"), "strong", "cheap", "candidate", "acme-corp", "doc-summary")
                .withTierSavings(new BigDecimal("0.000067"))
                .withLinkedRequest(UUID.randomUUID());

        logAndAwait(List.of(logged));

        assertThat(store.query().recent(10))
                .usingRecursiveFieldByFieldElementComparator(MONEY_BY_VALUE)
                .containsExactly(logged);
    }

    private RequestLogEntry tiered(String route, String tier, String costUsd, String tierSavingsUsd) {
        return new RequestLogEntry(
                UUID.randomUUID(), registeredApiKeyId(), null, route, "p", "m", null, null, false, "MISS", null,
                1, 1, new BigDecimal(costUsd), BigDecimal.ZERO, 10, 20, 1, List.of(), "OK", null, NOW,
                null, List.of(), tier, tier)
                .withTierSavings(tierSavingsUsd == null ? null : new BigDecimal(tierSavingsUsd));
    }

    @Test
    void tierSavingsAreTotalledPerTieredRouteFromTheLog() {
        logAndAwait(List.of(
                tiered("smart", "cheap", "0.002", "0.028"),
                tiered("smart", "strong", "0.030", "0"),
                tiered("other", "cheap", "0.001", "0.003"),
                tiered("smart", "cheap", "0", null),
                entryAt(NOW)));

        assertThat(store.tierSavings().tierSavingsByRoute())
                .usingRecursiveFieldByFieldElementComparator(MONEY_BY_VALUE)
                .containsExactly(
                        new RouteSavings("other", 1, 1, new BigDecimal("0.001"), new BigDecimal("0.003")),
                        new RouteSavings("smart", 2, 1, new BigDecimal("0.032"), new BigDecimal("0.028")));
    }

    @Test
    void anEmptyLogHasNoTierSavings() {
        assertThat(store.tierSavings().tierSavingsByRoute()).isEmpty();
    }

    @Test
    void anEntryMadeOnItsOwnLinksToNoOtherRequest() {
        logAndAwait(List.of(entryAt(NOW)));

        assertThat(store.query().recent(1).getFirst().linkedRequestId()).isNull();
    }

    @Test
    void anEntryForAnUntieredRouteHasNoTier() {
        logAndAwait(List.of(entryAt(NOW)));

        RequestLogEntry read = store.query().recent(1).getFirst();
        assertThat(read.tier()).isNull();
        assertThat(read.tierClassified()).isNull();
    }

    private RequestLogEntry onArm(String route, String arm, String status, int totalMs, String costUsd) {
        return new RequestLogEntry(
                UUID.randomUUID(), registeredApiKeyId(), null, route, "p", "m", null, null, false, "MISS", null,
                1, 1, new BigDecimal(costUsd), BigDecimal.ZERO, 5, totalMs, 1, List.of(), status, null, NOW,
                null, List.of(), null, null, arm);
    }

    @Test
    void abArmsAreComparedByRequestsErrorsLatencyAndCost() {
        logAndAwait(List.of(
                onArm("chat", "control", "OK", 100, "0.010"),
                onArm("chat", "control", "ERROR", 300, "0"),
                onArm("chat", "candidate", "OK", 50, "0.002"),
                onArm("other", "a", "OK", 10, "0.001"),
                entryAt(NOW)));

        assertThat(store.abArms().abArmStats())
                .usingRecursiveFieldByFieldElementComparator(MONEY_BY_VALUE)
                .containsExactly(
                        new ArmStats("chat", "candidate", 1, 0, 50, new BigDecimal("0.002")),
                        new ArmStats("chat", "control", 2, 1, 400, new BigDecimal("0.010")),
                        new ArmStats("other", "a", 1, 0, 10, new BigDecimal("0.001")));
    }

    @Test
    void anEmptyLogHasNoArms() {
        assertThat(store.abArms().abArmStats()).isEmpty();
    }

    @Test
    void anEntryForARouteWithoutAnAbSplitHasNoArm() {
        logAndAwait(List.of(entryAt(NOW)));

        assertThat(store.query().recent(1).getFirst().abArm()).isNull();
    }

    @Test
    void anEntryWithoutAttributionHeadersHasNoCustomerOrFeature() {
        logAndAwait(List.of(entryAt(NOW)));

        RequestLogEntry read = store.query().recent(1).getFirst();
        assertThat(read.customerId()).isNull();
        assertThat(read.featureId()).isNull();
    }

    @Test
    void usageCanBeGroupedByCustomerOrFeatureWithUnattributedRequestsTogether() {
        UUID key = registeredApiKeyId();
        logAndAwait(List.of(
                entry(key, NOW, new Usage("p", "m", "r", 1, 1, "0.000300", "0")).withAttribution("acme", "search"),
                entry(key, NOW, new Usage("p", "m", "r", 1, 1, "0.000200", "0")).withAttribution("globex", "search"),
                entry(key, NOW, new Usage("p", "m", "r", 1, 1, "0.000100", "0"))));

        assertThat(store.usage().query(NOW.minusSeconds(60), NOW.plusSeconds(60), "customer"))
                .extracting(UsageAggregate::groupValue).containsExactly("acme", "globex", "unattributed");
        assertThat(store.usage().query(NOW.minusSeconds(60), NOW.plusSeconds(60), "feature"))
                .extracting(UsageAggregate::groupValue).containsExactly("search", "unattributed");
    }

    @Test
    void absentOptionalFieldsAreReadBackAbsent() {
        var logged = new RequestLogEntry(
                UUID.randomUUID(), registeredApiKeyId(), null, null, null, null,
                null, null, false, "BYPASS", null,
                null, null, null, null,
                null, null, null, List.of(), "FAILED", "provider_unavailable", NOW);

        logAndAwait(List.of(logged));

        assertThat(store.query().recent(10)).containsExactly(logged);
    }

    @Test
    void recentIsNewestFirstAndRespectsTheLimit() {
        var oldest = entryAt(NOW);
        var middle = entryAt(NOW.plusSeconds(1));
        var newest = entryAt(NOW.plusSeconds(2));

        logAndAwait(List.of(middle, newest, oldest));

        assertThat(store.query().recent(2)).extracting(RequestLogEntry::id).containsExactly(newest.id(), middle.id());
    }

    @Test
    void olderThanPagesBackwardsFromACursorNewestFirst() {
        var oldest = entryAt(NOW);
        var middle = entryAt(NOW.plusSeconds(1));
        var newer = entryAt(NOW.plusSeconds(2));
        var newest = entryAt(NOW.plusSeconds(3));
        logAndAwait(List.of(middle, newest, oldest, newer));

        List<RequestLogEntry> page = store.query().olderThan(new RequestLogCursor(newest.createdAt(), newest.id()), 2);

        assertThat(page).extracting(RequestLogEntry::id).containsExactly(newer.id(), middle.id());
    }

    @Test
    void entriesSharingATimestampAreOrderedByIdSoPagingNeverSkipsOrRepeatsThem() {
        List<RequestLogEntry> tied = IntStream.range(0, 5).mapToObj(i -> entryAt(NOW)).toList();
        logAndAwait(tied);

        List<RequestLogEntry> first = store.query().recent(2);
        RequestLogEntry last = first.getLast();
        List<RequestLogEntry> rest = store.query().olderThan(new RequestLogCursor(last.createdAt(), last.id()), 10);

        List<String> expected = tied.stream().map(e -> e.id().toString()).sorted(Comparator.reverseOrder()).toList();
        assertThat(Stream.concat(first.stream(), rest.stream()).map(e -> e.id().toString()).toList())
                .containsExactlyElementsOf(expected);
    }

    @Test
    void nothingIsOlderThanTheOldestEntry() {
        var only = entryAt(NOW);
        logAndAwait(List.of(only));

        assertThat(store.query().olderThan(new RequestLogCursor(only.createdAt(), only.id()), 10)).isEmpty();
    }

    @Test
    void usageGroupsByModelSummingTokensAndCostsMostExpensiveFirst() {
        UUID key = registeredApiKeyId();
        logAndAwait(List.of(
                entry(key, NOW, new Usage("p", "cheap", "r", 10, 1, "0.000100", "0.000010")),
                entry(key, NOW, new Usage("p", "pricey", "r", 20, 2, "0.002000", "0")),
                entry(key, NOW, new Usage("p", "pricey", "r", 30, 3, "0.003000", "0.000500"))));

        List<UsageAggregate> usage = store.usage().query(NOW.minusSeconds(60), NOW.plusSeconds(60), "model");

        assertThat(usage)
                .usingRecursiveFieldByFieldElementComparator(MONEY_BY_VALUE)
                .containsExactly(
                        new UsageAggregate("pricey", 2, 50, 5, new BigDecimal("0.005"), new BigDecimal("0.0005")),
                        new UsageAggregate("cheap", 1, 10, 1, new BigDecimal("0.0001"), new BigDecimal("0.00001")));
    }

    @Test
    void usageCanBeGroupedByProviderRouteOrKey() {
        UUID keyA = registeredApiKeyId();
        UUID keyB = registeredApiKeyId();
        logAndAwait(List.of(
                entry(keyA, NOW, new Usage("openai", "m", "gpt", 1, 1, "0.000300", "0")),
                entry(keyB, NOW, new Usage("gemini", "m", "flash", 1, 1, "0.000100", "0"))));

        assertThat(store.usage().query(NOW.minusSeconds(60), NOW.plusSeconds(60), "provider"))
                .extracting(UsageAggregate::groupValue).containsExactly("openai", "gemini");
        assertThat(store.usage().query(NOW.minusSeconds(60), NOW.plusSeconds(60), "route"))
                .extracting(UsageAggregate::groupValue).containsExactly("gpt", "flash");
        assertThat(store.usage().query(NOW.minusSeconds(60), NOW.plusSeconds(60), "key"))
                .extracting(UsageAggregate::groupValue).containsExactly(keyA.toString(), keyB.toString());
    }

    @Test
    void usageCanBeLimitedToOneKeyWhileGroupedByAnotherDimension() {
        UUID keyA = registeredApiKeyId();
        UUID keyB = registeredApiKeyId();
        logAndAwait(List.of(
                entry(keyA, NOW, new Usage("openai", "gpt-a", "gpt", 1, 1, "0.000300", "0")),
                entry(keyA, NOW, new Usage("gemini", "flash-a", "flash", 1, 1, "0.000200", "0")),
                entry(keyB, NOW, new Usage("openai", "gpt-b", "gpt", 1, 1, "0.000100", "0"))));

        assertThat(store.usage().query(NOW.minusSeconds(60), NOW.plusSeconds(60), "model", Optional.of(keyA)))
                .extracting(UsageAggregate::groupValue).containsExactly("gpt-a", "flash-a");
        assertThat(store.usage().query(NOW.minusSeconds(60), NOW.plusSeconds(60), "provider", Optional.of(keyB)))
                .extracting(UsageAggregate::groupValue).containsExactly("openai");
    }

    @Test
    void usageCoversFromInclusiveToExclusive() {
        var justBeforeFrom = entryAt(NOW.minusMillis(1));
        var atFrom = entryAt(NOW);
        var justBeforeTo = entryAt(NOW.plusSeconds(59));
        var atTo = entryAt(NOW.plusSeconds(60));
        logAndAwait(List.of(justBeforeFrom, atFrom, justBeforeTo, atTo));

        List<UsageAggregate> usage = store.usage().query(NOW, NOW.plusSeconds(60), "model");

        assertThat(usage).singleElement().extracting(UsageAggregate::requestCount).isEqualTo(2L);
    }

    @Test
    void absentTokensAndCostsCountAsZero() {
        logAndAwait(List.of(entry(registeredApiKeyId(), NOW, new Usage("p", "m", "r", null, null, null, null))));

        UsageAggregate usage = store.usage().query(NOW.minusSeconds(60), NOW.plusSeconds(60), "model").getFirst();

        assertThat(usage.requestCount()).isEqualTo(1);
        assertThat(usage.inputTokens()).isZero();
        assertThat(usage.outputTokens()).isZero();
        assertThat(usage.costUsd()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(usage.savedUsd()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void anEmptyWindowHasNoUsage() {
        assertThat(store.usage().query(NOW, NOW.plusSeconds(60), "model")).isEmpty();
    }

    @Test
    void anUnknownGroupingIsRejected() {
        assertThatThrownBy(() -> store.usage().query(NOW, NOW.plusSeconds(60), "api_key_id; DROP TABLE request_log"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private RequestLogEntry sessionTurn(UUID apiKeyId, String sessionId, Instant createdAt, String model, String costUsd, List<String> toolCalls) {
        return new RequestLogEntry(
                UUID.randomUUID(), apiKeyId, null, "r", "p", model,
                null, null, false, "MISS", null,
                10, 5, new BigDecimal(costUsd), BigDecimal.ZERO,
                10, 20, 1, List.of(), "OK", null, createdAt,
                sessionId, toolCalls);
    }

    @Test
    void anEntryOutsideAnySessionHasNoSessionAndNoToolCalls() {
        var logged = entryAt(NOW);

        logAndAwait(List.of(logged));

        RequestLogEntry read = store.query().recent(1).getFirst();
        assertThat(read.sessionId()).isNull();
        assertThat(read.toolCalls()).isEmpty();
    }

    @Test
    void sessionsAreSummarisedPerKeyMostRecentlyActiveFirst() {
        UUID key = registeredApiKeyId();
        UUID otherKey = registeredApiKeyId();
        logAndAwait(List.of(
                sessionTurn(key, "older", NOW, "m", "0.000100", List.of()),
                sessionTurn(key, "older", NOW.plusSeconds(30), "m", "0.000200", List.of("search")),
                sessionTurn(key, "newer", NOW.plusSeconds(40), "m", "0.000050", List.of()),
                sessionTurn(otherKey, "older", NOW.plusSeconds(50), "m", "1.000000", List.of()),
                entry(key, NOW.plusSeconds(60), new Usage("p", "m", "r", 1, 1, "9.000000", "0"))));

        List<SessionSummary> sessions = store.sessions().sessions(key, 10);

        assertThat(sessions).extracting(SessionSummary::sessionId).containsExactly("newer", "older");
        SessionSummary older = sessions.get(1);
        assertThat(older.turns()).isEqualTo(2);
        assertThat(older.inputTokens()).isEqualTo(20);
        assertThat(older.outputTokens()).isEqualTo(10);
        assertThat(older.costUsd()).isEqualByComparingTo("0.0003");
        assertThat(older.startedAt()).isEqualTo(NOW);
        assertThat(older.lastActivityAt()).isEqualTo(NOW.plusSeconds(30));
        assertThat(older.durationMs()).isEqualTo(30_000);
    }

    @Test
    void theSessionListRespectsTheLimit() {
        UUID key = registeredApiKeyId();
        logAndAwait(List.of(
                sessionTurn(key, "a", NOW, "m", "0", List.of()),
                sessionTurn(key, "b", NOW.plusSeconds(1), "m", "0", List.of()),
                sessionTurn(key, "c", NOW.plusSeconds(2), "m", "0", List.of())));

        assertThat(store.sessions().sessions(key, 2)).extracting(SessionSummary::sessionId).containsExactly("c", "b");
    }

    @Test
    void aSessionTimelineListsItsRequestsOldestFirst() {
        UUID key = registeredApiKeyId();
        var second = sessionTurn(key, "run", NOW.plusSeconds(5), "m2", "0.000200", List.of("search"));
        var first = sessionTurn(key, "run", NOW, "m1", "0.000100", List.of());
        logAndAwait(List.of(
                second,
                first,
                sessionTurn(key, "other", NOW.plusSeconds(1), "m", "0", List.of()),
                sessionTurn(registeredApiKeyId(), "run", NOW.plusSeconds(2), "m", "0", List.of())));

        List<RequestLogEntry> timeline = store.sessions().timeline(key, "run");

        assertThat(timeline).extracting(RequestLogEntry::id).containsExactly(first.id(), second.id());
        assertThat(timeline.get(1).toolCalls()).containsExactly("search");
        assertThat(timeline.get(1).model()).isEqualTo("m2");
    }

    @Test
    void anUnknownSessionHasAnEmptyTimeline() {
        assertThat(store.sessions().timeline(registeredApiKeyId(), "nope")).isEmpty();
    }

    @Test
    void aSessionTimelineShowsToolResultInjectionDetectionsByRuleName() {
        UUID key = registeredApiKeyId();
        var flagged = sessionTurn(key, "run", NOW, "m", "0", List.of("fetch"))
                .withToolResultFlags(List.of("hidden_unicode", "ignore_instructions"));
        logAndAwait(List.of(flagged));

        assertThat(store.sessions().timeline(key, "run").getFirst().toolResultFlags())
                .containsExactly("hidden_unicode", "ignore_instructions");
    }

    @Test
    void anEntryWithoutToolResultDetectionsHasNoFlags() {
        logAndAwait(List.of(entryAt(NOW)));

        assertThat(store.query().recent(1).getFirst().toolResultFlags()).isEmpty();
    }
}
