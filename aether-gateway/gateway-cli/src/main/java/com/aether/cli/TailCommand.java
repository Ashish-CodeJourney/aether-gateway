package com.aether.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.ITypeConverter;
import picocli.CommandLine.Option;
import picocli.CommandLine.TypeConversionException;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

@Command(name = "tail", description = "Follow the gateway request log (polls GET /admin/requests). Ctrl-C to stop.")
final class TailCommand extends Leaf {

    private static final List<String> FIELDS = List.of(
            "created_at", "id", "status", "api_key_id", "route_alias", "provider", "model", "cache_outcome",
            "input_tokens", "output_tokens", "cost_usd", "total_ms");

    @Option(names = "--key", paramLabel = "KEY", description = "Only requests made with this API key (id or name).")
    String key;

    @Option(names = "--model", paramLabel = "MODEL", description = "Only requests whose model or route alias matches.")
    String model;

    @Option(names = "--interval", defaultValue = "2s", converter = IntervalConverter.class, paramLabel = "DURATION",
            description = "Poll interval, e.g. 500ms, 2s, 1m. Default: ${DEFAULT-VALUE}.")
    Duration interval;

    @Option(names = {"-n", "--lines"}, defaultValue = "10", description = "Backlog entries to print first. Default: ${DEFAULT-VALUE}.")
    int lines;

    @Option(names = "--limit", defaultValue = "100", description = "Entries fetched per poll. Default: ${DEFAULT-VALUE}.")
    int limit;

    @Option(names = "--max-pages", defaultValue = "10",
            description = "Pages fetched per poll while catching up on a burst of requests. Default: ${DEFAULT-VALUE}.")
    int maxPages;

    record Window(boolean started, Set<String> seen) {

        static final Window START = new Window(false, Set.of());

        Window {
            seen = Set.copyOf(seen);
        }
    }

    record Step(List<JsonNode> fresh, Window next, boolean gap) {
    }

    record Catchup(List<JsonNode> entries, boolean truncated) {

        Catchup {
            entries = List.copyOf(entries);
        }
    }

    static boolean reachesSeen(Window window, List<JsonNode> page, int limit) {
        return !window.started() || page.size() < limit || page.stream().anyMatch(entry -> window.seen().contains(Json.text(entry, "id")));
    }

    static String olderThan(JsonNode oldest, int limit) {
        return "/admin/requests?limit=" + limit + "&before=" + Json.text(oldest, "created_at") + "&beforeId=" + Json.text(oldest, "id");
    }

    static Step advance(Window window, Catchup catchup, int backlog, Predicate<JsonNode> filter) {
        List<JsonNode> batch = catchup.entries();
        List<JsonNode> unseen = batch.stream()
                .sorted(Comparator.comparing(entry -> Instant.parse(Json.text(entry, "created_at"))))
                .filter(entry -> !window.seen().contains(Json.text(entry, "id")))
                .filter(filter)
                .toList();
        List<JsonNode> fresh = window.started() ? unseen : unseen.subList(Math.max(0, unseen.size() - backlog), unseen.size());
        Set<String> ids = batch.stream().map(entry -> Json.text(entry, "id")).collect(Collectors.toUnmodifiableSet());
        return new Step(fresh, new Window(true, ids), catchup.truncated());
    }

    static Predicate<JsonNode> filter(Optional<String> keyId, Optional<String> model) {
        Predicate<JsonNode> byKey = entry -> keyId.map(id -> id.equals(Json.text(entry, "api_key_id"))).orElse(true);
        Predicate<JsonNode> byModel = entry -> model.map(m -> m.equals(Json.text(entry, "model")) || m.equals(Json.text(entry, "route_alias"))).orElse(true);
        return byKey.and(byModel);
    }

    static String line(JsonNode entry) {
        return FIELDS.stream().map(field -> Json.text(entry, field)).collect(Collectors.joining("\t"));
    }

    @Override
    protected int execute(Context context) {
        AdminClient admin = context.admin();
        Optional<String> keyId = Optional.ofNullable(key).map(reference -> CostCommands.resolveKeyId(admin.get("/admin/api-keys"), reference)
                .orElseThrow(() -> new CliException("NOT_FOUND", "No API key with id or name '" + reference + "'",
                        "List keys with `aether keys list`", CliException.DOMAIN_FAILURE)));
        Predicate<JsonNode> filter = filter(keyId, Optional.ofNullable(model));
        return follow(context, admin, filter);
    }

    private int follow(Context context, AdminClient admin, Predicate<JsonNode> filter) {
        Window window = Window.START;
        do {
            window = poll(context, admin, filter, window);
        } while (context.environment().sleeper().pause(interval));
        return 0;
    }

    private Window poll(Context context, AdminClient admin, Predicate<JsonNode> filter, Window window) {
        try {
            Step step = advance(window, catchUp(admin, window), lines, filter);
            if (step.gap()) {
                context.output().note("Warning: more than " + limit * maxPages + " requests arrived between polls; some may have been missed (raise --limit or --max-pages, or lower --interval)");
            }
            step.fresh().forEach(entry -> context.output().record(entry, line(entry)));
            return step.next();
        } catch (CliException failure) {
            if (!failure.isTransient()) {
                throw failure;
            }
            context.output().note("Warning: " + failure.code() + " - " + failure.getMessage() + "; retrying in " + interval.toMillis() + "ms");
            return window;
        }
    }

    private Catchup catchUp(AdminClient admin, Window window) {
        List<JsonNode> newest = fetch(admin, "/admin/requests?limit=" + limit);
        return catchUp(admin, window, newest, newest, 1);
    }

    private Catchup catchUp(AdminClient admin, Window window, List<JsonNode> entries, List<JsonNode> page, int pages) {
        if (reachesSeen(window, page, limit)) {
            return new Catchup(entries, false);
        }
        if (pages >= maxPages) {
            return new Catchup(entries, true);
        }
        List<JsonNode> older = fetch(admin, olderThan(page.getLast(), limit));
        return catchUp(admin, window, Stream.concat(entries.stream(), older.stream()).toList(), older, pages + 1);
    }

    private static List<JsonNode> fetch(AdminClient admin, String path) {
        return StreamSupport.stream(admin.get(path).spliterator(), false).toList();
    }

    static final class IntervalConverter implements ITypeConverter<Duration> {
        private static final Pattern FORMAT = Pattern.compile("(\\d+)(ms|s|m)");

        @Override
        public Duration convert(String value) {
            Matcher matcher = FORMAT.matcher(value);
            if (!matcher.matches()) {
                throw new TypeConversionException("'" + value + "' is not a duration like 500ms, 2s or 1m");
            }
            long amount = Long.parseLong(matcher.group(1));
            return switch (matcher.group(2)) {
                case "ms" -> Duration.ofMillis(amount);
                case "s" -> Duration.ofSeconds(amount);
                default -> Duration.ofMinutes(amount);
            };
        }
    }
}
