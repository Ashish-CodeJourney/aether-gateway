package com.aether.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParameterException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

@Command(name = "cost", description = "Token and cost usage.", subcommands = CostCommands.Report.class)
final class CostCommands {

    enum GroupBy { model, provider, key }

    private static final List<String> COUNTS = List.of("requestCount", "inputTokens", "outputTokens");
    private static final List<String> MONEY = List.of("costUsd", "savedUsd");

    static List<JsonNode> byCostDescending(JsonNode rows) {
        return StreamSupport.stream(rows.spliterator(), false)
                .sorted(Comparator.comparing((JsonNode row) -> row.path("costUsd").decimalValue()).reversed())
                .toList();
    }

    static ObjectNode totals(List<JsonNode> rows) {
        ObjectNode totals = Json.object();
        COUNTS.forEach(field -> totals.put(field, rows.stream().mapToLong(row -> row.path(field).asLong()).sum()));
        MONEY.forEach(field -> totals.put(field,
                rows.stream().map(row -> row.path(field).decimalValue()).reduce(BigDecimal.ZERO, BigDecimal::add)));
        return totals;
    }

    static Table table(GroupBy groupBy, List<JsonNode> rows) {
        return Table.of(List.of(groupBy.name().toUpperCase(), "REQUESTS", "INPUT_TOKENS", "OUTPUT_TOKENS", "COST_USD", "SAVED_USD"),
                rows.stream().map(row -> Stream.concat(Stream.of(Json.text(row, "groupValue")),
                        Stream.concat(COUNTS.stream(), MONEY.stream()).map(field -> Json.text(row, field))).toList()).toList());
    }

    static Optional<String> resolveKeyId(JsonNode keys, String reference) {
        return StreamSupport.stream(keys.spliterator(), false)
                .filter(key -> reference.equals(Json.text(key, "id")) || reference.equals(Json.text(key, "name")))
                .map(key -> Json.text(key, "id"))
                .findFirst();
    }

    @Command(name = "report", description = "Aggregate usage and cost over a time window.")
    static final class Report extends Leaf {
        @Option(names = "--since", defaultValue = "30d", paramLabel = "WHEN",
                description = "Window start: relative (30d, 12h, 45m) or ISO date/instant. Default: ${DEFAULT-VALUE}.")
        String since;

        @Option(names = "--group-by", paramLabel = "DIMENSION", description = "One of: ${COMPLETION-CANDIDATES}. Default: model, or key with --key.")
        GroupBy groupBy;

        @Option(names = "--key", paramLabel = "KEY", description = "Only this API key (id or name). Implies --group-by key.")
        String key;

        @Override
        protected int execute(Context context) {
            Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
            Instant from = Since.parse(since, now).orElseThrow(() -> new ParameterException(spec.commandLine(),
                    "Invalid --since '" + since + "': use e.g. 7d, 12h, 30m, 2026-11-01 or 2026-11-01T00:00:00Z"));
            if (key != null && groupBy != null && groupBy != GroupBy.key) {
                throw new ParameterException(spec.commandLine(), "--key filters per-key rows, so it needs --group-by key (or no --group-by)");
            }
            GroupBy grouping = key != null ? GroupBy.key : Optional.ofNullable(groupBy).orElse(GroupBy.model);
            AdminClient admin = context.admin();
            Optional<String> keyId = Optional.ofNullable(key).map(reference -> resolveKeyId(admin.get("/admin/api-keys"), reference)
                    .orElseThrow(() -> new CliException("NOT_FOUND", "No API key with id or name '" + reference + "'",
                            "List keys with `aether keys list`", CliException.DOMAIN_FAILURE)));
            JsonNode usage = admin.get("/admin/usage?from=" + encode(from) + "&to=" + encode(now) + "&groupBy=" + grouping.name());
            List<JsonNode> rows = byCostDescending(usage).stream()
                    .filter(row -> keyId.map(id -> id.equals(Json.text(row, "groupValue"))).orElse(true))
                    .toList();
            context.output().result(Output.Result.of(data(from, now, grouping, rows), withTotal(table(grouping, rows), rows)));
            return 0;
        }

        private static Table withTotal(Table table, List<JsonNode> rows) {
            ObjectNode totals = totals(rows);
            return table.withFooter(Stream.concat(Stream.of("TOTAL"),
                    Stream.concat(COUNTS.stream(), MONEY.stream()).map(field -> Json.text(totals, field))).toList());
        }

        private static ObjectNode data(Instant from, Instant to, GroupBy grouping, List<JsonNode> rows) {
            ObjectNode data = Json.object().put("from", from.toString()).put("to", to.toString()).put("groupBy", grouping.name());
            ArrayNode array = data.putArray("rows");
            rows.forEach(array::add);
            data.set("totals", totals(rows));
            return data;
        }

        private static String encode(Instant instant) {
            return URLEncoder.encode(instant.toString(), StandardCharsets.UTF_8);
        }
    }
}
