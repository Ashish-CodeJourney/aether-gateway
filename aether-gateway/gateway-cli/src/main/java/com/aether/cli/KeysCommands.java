package com.aether.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

@Command(name = "keys", description = "Manage gateway API keys.",
        subcommands = {KeysCommands.ListKeys.class, KeysCommands.CreateKey.class, KeysCommands.RevokeKey.class, KeysCommands.Allowlist.class,
                KeysCommands.CustomerBudgets.class,
                KeysCommands.ProviderCredentials.class, KeysCommands.Anomaly.class})
final class KeysCommands {

    static Table table(JsonNode keys) {
        return Table.of(List.of("ID", "NAME", "PREFIX", "STATUS", "TAGS"),
                StreamSupport.stream(keys.spliterator(), false).map(KeysCommands::row).toList());
    }

    private static List<String> row(JsonNode key) {
        return List.of(
                Json.text(key, "id"),
                Json.text(key, "name"),
                Json.text(key, "key_prefix"),
                key.path("enabled").asBoolean(false) ? "enabled" : "disabled",
                String.join(",", StreamSupport.stream(key.path("tags").spliterator(), false).map(JsonNode::asString).toList()));
    }

    @Command(name = "list", description = "List API keys.")
    static final class ListKeys extends Leaf {
        @Override
        protected int execute(Context context) {
            JsonNode keys = context.admin().get("/admin/api-keys");
            context.output().result(Output.Result.of(keys, table(keys)));
            return 0;
        }
    }

    @Command(name = "create", description = "Create an API key; prints the raw key (shown only once) on stdout.")
    static final class CreateKey extends Leaf {
        @Option(names = "--name", required = true, description = "Human-readable key name.")
        String name;

        @Option(names = "--tag", description = "Tag to attach (repeatable).")
        List<String> tags = List.of();

        @Option(names = "--rps-limit", description = "Requests per second limit.")
        Integer rpsLimit;

        @Option(names = "--concurrency-limit", description = "Concurrent request limit.")
        Integer concurrencyLimit;

        @Option(names = "--monthly-token-budget", description = "Monthly token budget.")
        Long monthlyTokenBudget;

        @Option(names = "--max-reasoning-budget", description = "Maximum reasoning budget, in tokens, a request may ask for.")
        Integer maxReasoningBudget;

        @Override
        protected int execute(Context context) {
            ObjectNode body = Json.object().put("name", name);
            tags.forEach(body.putArray("tags")::add);
            body.put("rps_limit", rpsLimit).put("concurrency_limit", concurrencyLimit).put("monthly_token_budget", monthlyTokenBudget)
                    .put("max_reasoning_budget_tokens", maxReasoningBudget);
            JsonNode created = context.admin().post("/admin/api-keys", body);
            String id = Json.text(created.path("summary"), "id");
            context.output().result(Output.Result.of(created, Table.single(Json.text(created, "raw_key")))
                    .withNote("Created API key " + id + " (" + name + "). Store the key now: it will not be shown again."));
            return 0;
        }
    }

    @Command(name = "revoke", description = "Revoke (delete) an API key by id.")
    static final class RevokeKey extends Leaf {
        @Parameters(paramLabel = "ID", description = "Key id, as shown by `aether keys list`.")
        String id;

        @Override
        protected int execute(Context context) {
            context.admin().delete("/admin/api-keys/" + id);
            context.output().result(Output.Result.of(Json.object().put("id", id).put("revoked", true), Table.single(id))
                    .withNote("Revoked API key " + id));
            return 0;
        }
    }

    @Command(name = "allowlist",
            description = "Show a key's IP allowlist, or replace it with --ip (repeatable) or empty it with --clear.")
    static final class Allowlist extends Leaf {
        @Parameters(paramLabel = "ID", description = "Key id, as shown by `aether keys list`.")
        String id;

        @Option(names = "--ip", description = "Address or CIDR block the key may be used from (repeatable).")
        List<String> ips = List.of();

        @Option(names = "--clear", description = "Remove the restriction: the key may be used from any address.")
        boolean clear;

        @Override
        protected int execute(Context context) {
            String path = "/admin/api-keys/" + id + "/ip-allowlist";
            if (ips.isEmpty() && !clear) {
                JsonNode current = context.admin().get(path);
                context.output().result(Output.Result.of(current, entries(current)));
                return 0;
            }
            ObjectNode body = Json.object();
            var array = body.putArray("allowed_ips");
            ips.forEach(array::add);
            JsonNode stored = context.admin().put(path, body);
            String note = ips.isEmpty()
                    ? "API key " + id + " may now be used from any address"
                    : "API key " + id + " may now be used only from " + String.join(", ", ips);
            context.output().result(Output.Result.of(stored, entries(stored)).withNote(note));
            return 0;
        }

        private static Table entries(JsonNode allowlist) {
            return Table.of(List.of("ALLOWED IP"), StreamSupport.stream(allowlist.path("allowed_ips").spliterator(), false)
                    .map(entry -> List.of(entry.asString())).toList());
        }
    }

    @Command(name = "anomaly",
            description = "Show a key's spend anomaly settings and pause state, watch it with --action, stop with --off, or --unpause it.")
    static final class Anomaly extends Leaf {
        @Parameters(paramLabel = "ID", description = "Key id, as shown by `aether keys list`.")
        String id;

        @Option(names = "--action", description = "alert (notify only) or block (notify and pause the key).")
        String action;

        @Option(names = "--multiplier", description = "Alert when window spend is more than this many times the baseline (default 5).")
        java.math.BigDecimal multiplier;

        @Option(names = "--min-spend-usd", description = "Ignore spikes below this spend in the window (default 1.00).")
        java.math.BigDecimal minSpendUsd;

        @Option(names = "--unpause", description = "Let a key paused by a spend anomaly serve again.")
        boolean unpause;

        @Option(names = "--off", description = "Stop watching the key's spend.")
        boolean off;

        @Override
        protected int execute(Context context) {
            String path = "/admin/api-keys/" + id + "/spend-anomaly";
            if (off) {
                context.admin().delete(path);
                context.output().result(Output.Result.of(Json.object().put("id", id).put("watched", false), Table.single(id))
                        .withNote("API key " + id + " is no longer watched for spend anomalies"));
                return 0;
            }
            if (unpause) {
                JsonNode state = context.admin().post(path + "/unpause", Json.object());
                context.output().result(Output.Result.of(state, state(state)).withNote("API key " + id + " unpaused"));
                return 0;
            }
            if (action == null) {
                JsonNode state = context.admin().get(path);
                context.output().result(Output.Result.of(state, state(state)));
                return 0;
            }
            ObjectNode body = Json.object().put("anomaly_action", action).put("multiplier", multiplier).put("min_spend_usd", minSpendUsd);
            JsonNode stored = context.admin().put(path, body);
            context.output().result(Output.Result.of(stored, state(stored))
                    .withNote("API key " + id + " is watched for spend anomalies (" + action + ")"));
            return 0;
        }

        private static Table state(JsonNode state) {
            return Table.of(List.of("ACTION", "MULTIPLIER", "MIN SPEND USD", "STATE", "ALERTS"), List.of(List.of(
                    state.path("anomaly_action").asString(),
                    state.path("multiplier").asString(),
                    state.path("min_spend_usd").asString(),
                    state.path("paused").asBoolean(false) ? "paused" : "active",
                    state.path("alert_count").asString())));
        }
    }

    @Command(name = "customer-budgets",
            description = "Show a key's monthly dollar budgets per end customer, or replace them with --default and --customer, "
                    + "or remove them with --clear.")
    static final class CustomerBudgets extends Leaf {
        @Parameters(paramLabel = "ID", description = "Key id, as shown by `aether keys list`.")
        String id;

        @Option(names = "--default", paramLabel = "USD", description = "Monthly budget for every customer without an override.")
        BigDecimal defaultUsd;

        @Option(names = "--customer", paramLabel = "CUSTOMER=USD", description = "Monthly budget for one customer (repeatable).")
        Map<String, BigDecimal> customers = new LinkedHashMap<>();

        @Option(names = "--clear", description = "Remove every customer budget on the key.")
        boolean clear;

        @Override
        protected int execute(Context context) {
            String path = "/admin/api-keys/" + id + "/customer-budgets";
            if (defaultUsd == null && customers.isEmpty() && !clear) {
                JsonNode current = context.admin().get(path);
                context.output().result(Output.Result.of(current, rows(current)));
                return 0;
            }
            ObjectNode body = Json.object();
            if (defaultUsd != null) {
                body.put("default_monthly_usd", defaultUsd);
            }
            ObjectNode overrides = body.putObject("overrides");
            customers.forEach(overrides::put);
            JsonNode stored = context.admin().put(path, body);
            String note = defaultUsd == null && customers.isEmpty()
                    ? "API key " + id + " now has no customer budgets"
                    : "Replaced the customer budgets of API key " + id;
            context.output().result(Output.Result.of(stored, rows(stored)).withNote(note));
            return 0;
        }

        private static Table rows(JsonNode budgets) {
            List<List<String>> rows = new ArrayList<>();
            JsonNode defaultUsd = budgets.path("default_monthly_usd");
            if (defaultUsd.isNumber()) {
                rows.add(List.of("*", defaultUsd.decimalValue().toPlainString()));
            }
            budgets.path("overrides").properties()
                    .forEach(entry -> rows.add(List.of(entry.getKey(), entry.getValue().decimalValue().toPlainString())));
            return Table.of(List.of("CUSTOMER", "MONTHLY USD"), rows);
        }
    }

    @Command(name = "provider-credentials",
            description = "Show which stored provider credential a key brings per provider, replace it with --set "
                    + "provider=credential (repeatable), or remove it with --clear.")
    static final class ProviderCredentials extends Leaf {
        @Parameters(paramLabel = "ID", description = "Key id, as shown by `aether keys list`.")
        String id;

        @Option(names = "--set", description = "provider=credential: this key calls that provider with that stored credential (repeatable).")
        List<String> mappings = List.of();

        @Option(names = "--clear", description = "Remove every mapping: the key uses each provider's own credential.")
        boolean clear;

        @Override
        protected int execute(Context context) {
            String path = "/admin/api-keys/" + id + "/provider-credentials";
            if (mappings.isEmpty() && !clear) {
                JsonNode current = context.admin().get(path);
                context.output().result(Output.Result.of(current, rows(current)));
                return 0;
            }
            ObjectNode body = Json.object();
            ObjectNode providers = body.putObject("providers");
            mappings.forEach(mapping -> {
                int equals = mapping.indexOf('=');
                if (equals <= 0 || equals == mapping.length() - 1) {
                    throw new CliException("BAD_MAPPING", "Expected provider=credential, got '" + mapping + "'",
                            "Write it as e.g. --set openai-main=team-a-openai", CliException.USAGE);
                }
                providers.put(mapping.substring(0, equals), mapping.substring(equals + 1));
            });
            JsonNode stored = context.admin().put(path, body);
            String note = mappings.isEmpty()
                    ? "API key " + id + " now uses every provider's own credential"
                    : "API key " + id + " now brings its own credential for " + String.join(", ", providers.propertyNames());
            context.output().result(Output.Result.of(stored, rows(stored)).withNote(note));
            return 0;
        }

        private static Table rows(JsonNode mapping) {
            return Table.of(List.of("PROVIDER", "CREDENTIAL"), mapping.path("providers").properties().stream()
                    .map(entry -> List.of(entry.getKey(), entry.getValue().asString())).toList());
        }
    }
}
