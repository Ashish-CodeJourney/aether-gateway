package com.aether.cli;

import picocli.CommandLine.Command;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

@Command(name = "routes", description = "Inspect and hot-reload the routing policy.",
        subcommands = {RoutesCommands.Show.class, RoutesCommands.Reload.class})
final class RoutesCommands {

    static Table table(JsonNode routes) {
        return Table.of(List.of("ALIAS", "#", "PROVIDER", "MODEL", "WEIGHT"),
                StreamSupport.stream(routes.spliterator(), false).flatMap(RoutesCommands::rows).toList());
    }

    private static Stream<List<String>> rows(JsonNode route) {
        List<JsonNode> chain = StreamSupport.stream(route.path("chain").spliterator(), false).toList();
        return IntStream.range(0, chain.size()).mapToObj(position -> List.of(
                Json.text(route, "alias"),
                String.valueOf(position + 1),
                Json.text(chain.get(position), "provider"),
                Json.text(chain.get(position), "model"),
                Json.text(chain.get(position), "weight")));
    }

    @Command(name = "show", description = "Show every route alias and its failover chain.")
    static final class Show extends Leaf {
        @Override
        protected int execute(Context context) {
            JsonNode routes = context.admin().get("/admin/routes");
            context.output().result(Output.Result.of(routes, table(routes)));
            return 0;
        }
    }

    @Command(name = "reload", description = "Hot-reload routing.yaml on the gateway.")
    static final class Reload extends Leaf {
        @Override
        protected int execute(Context context) {
            context.admin().post("/admin/routes/reload", Json.object());
            context.output().result(Output.Result.of(Json.object().put("reloaded", true), Table.single("reloaded"))
                    .withNote("Routing policy reloaded"));
            return 0;
        }
    }
}
