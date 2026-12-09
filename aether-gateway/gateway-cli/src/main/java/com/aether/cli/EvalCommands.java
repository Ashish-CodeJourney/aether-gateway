package com.aether.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.StreamSupport;

@Command(name = "eval", description = "Evaluate prompt versions against their golden cases.",
        subcommands = {EvalCommands.Run.class, EvalCommands.Show.class})
final class EvalCommands {

    static Table table(JsonNode run) {
        return Table.of(List.of("CASE", "RESULT", "LATENCY_MS", "COST_USD", "FAILURE"),
                StreamSupport.stream(run.path("cases").spliterator(), false)
                        .map(c -> List.of(
                                Json.text(c, "name"),
                                c.path("passed").asBoolean() ? "pass" : "fail",
                                Json.text(c, "latency_ms"),
                                Json.text(c, "cost_usd"),
                                Json.text(c, "failure")))
                        .toList());
    }

    static int report(Leaf.Context context, JsonNode run) {
        boolean passed = run.path("passed").asBoolean();
        context.output().result(Output.Result.of(run, table(run)).withNote("%s@%s %s: score %s (min %s), run %s".formatted(
                Json.text(run, "prompt"), Json.text(run, "version"), passed ? "passed" : "failed",
                Json.text(run, "score"), Json.text(run, "min_score"), Json.text(run, "id"))));
        return passed ? 0 : CliException.DOMAIN_FAILURE;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    @Command(name = "run", description = "Run a prompt version's evaluation cases through the gateway. Exits 1 when the run fails.")
    static final class Run extends Leaf {
        @Parameters(index = "0", paramLabel = "PROMPT", description = "Prompt name.")
        String prompt;

        @Parameters(index = "1", paramLabel = "VERSION", description = "Version number to evaluate.")
        int version;

        @Option(names = "--model", required = true, paramLabel = "ALIAS", description = "Route alias the cases are sent to.")
        String model;

        @Option(names = "--min-score", paramLabel = "SCORE", description = "Share of cases that must pass (0-1). Default: 1.0.")
        Double minScore;

        @Option(names = "--judge-model", paramLabel = "ALIAS", description = "Route alias that grades judge cases. Default: the gateway's aether.evaluation.judge-model.")
        String judgeModel;

        @Override
        protected int execute(Context context) {
            ObjectNode body = Json.object().put("model", model);
            if (minScore != null) {
                body.put("min_score", minScore);
            }
            if (judgeModel != null) {
                body.put("judge_model", judgeModel);
            }
            return report(context, context.admin().post(
                    "/admin/prompts/" + encode(prompt) + "/versions/" + version + "/evaluate", body));
        }
    }

    @Command(name = "show", description = "Show a stored evaluation run. Exits 1 when the run failed.")
    static final class Show extends Leaf {
        @Parameters(index = "0", paramLabel = "RUN_ID", description = "Evaluation run id.")
        String id;

        @Override
        protected int execute(Context context) {
            return report(context, context.admin().get("/admin/evaluations/" + encode(id)));
        }
    }
}
