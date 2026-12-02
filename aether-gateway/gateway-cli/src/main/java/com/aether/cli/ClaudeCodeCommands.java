package com.aether.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

@Command(name = "claude-code", description = "Point Claude Code at the gateway.", subcommands = ClaudeCodeCommands.Setup.class)
final class ClaudeCodeCommands {

    static final String BASE_URL = "ANTHROPIC_BASE_URL";
    static final String AUTH_TOKEN = "ANTHROPIC_AUTH_TOKEN";
    private static final String REDACTED = "****";

    enum Scope { user, project, local }

    static ObjectNode merge(JsonNode existing, Path source, String gatewayUrl, String token) {
        if (!existing.isObject()) {
            throw invalid(source, "the top level is not a JSON object");
        }
        ObjectNode merged = (ObjectNode) existing.deepCopy();
        JsonNode env = merged.path("env");
        if (!env.isMissingNode() && !env.isObject()) {
            throw invalid(source, "\"env\" is not a JSON object");
        }
        ObjectNode targetEnv = env.isObject() ? (ObjectNode) env : merged.putObject("env");
        targetEnv.put(BASE_URL, gatewayUrl).put(AUTH_TOKEN, token);
        return merged;
    }

    static String redact(String token) {
        return token.length() > 8 ? token.substring(0, 6) + REDACTED : REDACTED;
    }

    static List<String> lines(Optional<JsonNode> settings) {
        return settings.map(Json::pretty).map(text -> text.lines().toList()).orElse(List.of());
    }

    static Path settingsFile(Scope scope, Environment environment) {
        Path base = scope == Scope.user ? environment.home() : environment.workingDirectory();
        String fileName = scope == Scope.local ? "settings.local.json" : "settings.json";
        return base.resolve(".claude").resolve(fileName);
    }

    private static CliException invalid(Path source, String reason) {
        return new CliException("SETTINGS_INVALID", "Refusing to modify " + source + ": " + reason,
                "Fix or move the file, then re-run", CliException.DOMAIN_FAILURE);
    }

    @Command(name = "setup", description = {
            "Write ANTHROPIC_BASE_URL and ANTHROPIC_AUTH_TOKEN into Claude Code's settings.json env block,",
            "merging with existing settings. Claude Code then sends /v1/messages through the gateway."})
    static final class Setup extends Leaf {
        @Option(names = "--key", paramLabel = "API_KEY", description = "Gateway API key for Claude Code to use. Default: $AETHER_API_KEY.")
        String key;

        @Option(names = "--gateway-url", paramLabel = "URL", description = "Gateway base URL Claude Code should call. Default: the configured aether URL.")
        String gatewayUrl;

        @Option(names = "--scope", defaultValue = "user", paramLabel = "SCOPE",
                description = "user (~/.claude/settings.json), local (./.claude/settings.local.json, not committed) or project (./.claude/settings.json). Default: ${DEFAULT-VALUE}.")
        Scope scope;

        @Option(names = {"-n", "--dry-run"}, description = "Print the diff; change nothing.")
        boolean dryRun;

        @Override
        protected int execute(Context context) {
            String token = Optional.ofNullable(key).filter(value -> !value.isBlank())
                    .or(() -> context.environment().variable("AETHER_API_KEY"))
                    .orElseThrow(() -> new CliException("CONFIG_MISSING", "No gateway API key for Claude Code",
                            "Pass --key <api-key> or set AETHER_API_KEY (create one with `aether keys create --name claude-code`)",
                            CliException.CONFIG_ERROR));
            String url = Optional.ofNullable(gatewayUrl).filter(value -> !value.isBlank())
                    .map(value -> value.replaceAll("/+$", ""))
                    .orElseGet(() -> context.settings().url());
            Path file = settingsFile(scope, context.environment());
            Optional<JsonNode> before = read(file);
            ObjectNode after = merge(before.orElseGet(Json::object), file, url, token);
            boolean changed = before.map(existing -> !existing.equals(after)).orElse(true);
            List<String> diff = LineDiff.diff(lines(before.map(node -> redacted(node, file))), lines(Optional.of(redacted(after, file))));
            boolean written = changed && !dryRun;
            if (written) {
                write(file, Json.pretty(after));
            }
            context.output().result(Output.Result.of(data(file, changed, written, diff), table(file, diff)));
            notes(context.output(), url, changed);
            return 0;
        }

        private Table table(Path file, List<String> diff) {
            if (!dryRun) {
                return Table.single(file.toString());
            }
            return Table.of(List.of(), Stream.concat(
                    Stream.of("--- " + file, "+++ " + file), diff.stream()).map(List::of).toList());
        }

        private ObjectNode data(Path file, boolean changed, boolean written, List<String> diff) {
            ObjectNode data = Json.object().put("path", file.toString()).put("scope", scope.name())
                    .put("changed", changed).put("written", written);
            ArrayNode lines = data.putArray("diff");
            diff.forEach(lines::add);
            return data;
        }

        private void notes(Output output, String url, boolean changed) {
            if (!changed) {
                output.note("Claude Code is already configured for " + url + "; nothing to change");
                return;
            }
            if (scope == Scope.project) {
                output.note("Warning: project settings are usually committed to version control and now contain an API key;"
                        + " prefer --scope local or --scope user, or keep .claude/settings.json out of git");
            }
            output.note((dryRun ? "Would point" : "Pointed") + " Claude Code at " + url
                    + " (requests go to " + url + "/v1/messages). Restart Claude Code to pick it up.");
        }

        private static JsonNode redacted(JsonNode settings, Path file) {
            String token = settings.path("env").path(AUTH_TOKEN).asString("");
            return token.isEmpty() ? settings : merge(settings, file, settings.path("env").path(BASE_URL).asString(""), redact(token));
        }

        private static Optional<JsonNode> read(Path file) {
            if (!Files.exists(file)) {
                return Optional.empty();
            }
            try {
                String text = Files.readString(file);
                return text.isBlank() ? Optional.empty() : Optional.of(Json.tryParse(text).orElseThrow(() -> invalid(file, "it is not valid JSON")));
            } catch (IOException e) {
                throw new CliException("SETTINGS_UNREADABLE", "Cannot read " + file + ": " + e.getMessage(),
                        "Check the file's permissions", CliException.DOMAIN_FAILURE);
            }
        }

        private static void write(Path file, String content) {
            try {
                Files.createDirectories(file.getParent());
                Files.writeString(file, content);
            } catch (IOException e) {
                throw new CliException("SETTINGS_UNWRITABLE", "Cannot write " + file + ": " + e.getMessage(),
                        "Check the directory's permissions", CliException.DOMAIN_FAILURE);
            }
        }
    }
}
