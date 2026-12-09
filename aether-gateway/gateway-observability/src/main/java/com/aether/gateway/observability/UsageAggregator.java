package com.aether.gateway.observability;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.UsageAggregate;

import java.util.UUID;
import java.util.Optional;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class UsageAggregator {

    private static final Map<String, Function<RequestLogEntry, Object>> GROUPINGS = Map.of(
            "key", RequestLogEntry::apiKeyId,
            "provider", RequestLogEntry::provider,
            "model", RequestLogEntry::model,
            "route", RequestLogEntry::routeAlias,
            "customer", e -> attributed(e.customerId()),
            "feature", e -> attributed(e.featureId()));

    public static final String UNATTRIBUTED = "unattributed";

    private static String attributed(String value) {
        return value == null ? UNATTRIBUTED : value;
    }

    private UsageAggregator() {
    }

    public static List<UsageAggregate> aggregate(
            List<RequestLogEntry> entries, Instant from, Instant to, String groupBy, Optional<UUID> apiKeyId) {
        return aggregate(entries.stream().filter(e -> apiKeyId.map(id -> id.equals(e.apiKeyId())).orElse(true)).toList(), from, to, groupBy);
    }

    public static List<UsageAggregate> aggregate(List<RequestLogEntry> entries, Instant from, Instant to, String groupBy) {
        Function<RequestLogEntry, Object> grouping = GROUPINGS.get(groupBy);
        if (grouping == null) {
            throw new IllegalArgumentException("Unknown groupBy value: " + groupBy + " (expected one of " + GROUPINGS.keySet() + ")");
        }
        return entries.stream()
                .filter(e -> !e.createdAt().isBefore(from) && e.createdAt().isBefore(to))
                .collect(Collectors.groupingBy(e -> String.valueOf(grouping.apply(e))))
                .entrySet().stream()
                .map(group -> aggregateGroup(group.getKey(), group.getValue()))
                .sorted(Comparator.comparing(UsageAggregate::costUsd).reversed())
                .toList();
    }

    private static UsageAggregate aggregateGroup(String groupValue, List<RequestLogEntry> group) {
        return new UsageAggregate(
                groupValue,
                group.size(),
                group.stream().mapToLong(e -> Objects.requireNonNullElse(e.inputTokens(), 0)).sum(),
                group.stream().mapToLong(e -> Objects.requireNonNullElse(e.outputTokens(), 0)).sum(),
                sum(group, RequestLogEntry::costUsd),
                sum(group, RequestLogEntry::savedUsd));
    }

    private static BigDecimal sum(List<RequestLogEntry> group, Function<RequestLogEntry, BigDecimal> amount) {
        return group.stream().map(amount).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
