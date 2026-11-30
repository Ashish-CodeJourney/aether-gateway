package com.aether.cli;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.PrintStream;
import java.util.Optional;

public record Output(Format format, PrintStream out, PrintStream err) {

    public enum Format { HUMAN, PLAIN, JSON }

    public record Result(JsonNode data, Table table, Optional<String> note) {

        public static Result of(JsonNode data, Table table) {
            return new Result(data, table, Optional.empty());
        }

        public Result withNote(String note) {
            return new Result(data, table, Optional.of(note));
        }
    }

    public static Format choose(boolean json, boolean plain, boolean interactive) {
        if (json) {
            return Format.JSON;
        }
        return plain || !interactive ? Format.PLAIN : Format.HUMAN;
    }

    public void result(Result result) {
        out.print(switch (format) {
            case JSON -> Json.compact(envelope(result.data())) + "\n";
            case PLAIN -> result.table().plain();
            case HUMAN -> result.table().human();
        });
        out.flush();
        result.note().ifPresent(err::println);
    }

    public void record(JsonNode data, String line) {
        out.println(format == Format.JSON ? Json.compact(data) : line);
        out.flush();
    }

    public void note(String message) {
        err.println(message);
    }

    public int failure(CliException failure) {
        if (format == Format.JSON) {
            ObjectNode error = Json.object()
                    .put("code", failure.code())
                    .put("message", failure.getMessage())
                    .put("fix", failure.fix())
                    .put("transient", failure.isTransient());
            out.println(Json.compact(Json.object().put("ok", false).set("error", error)));
            out.flush();
        }
        err.println("Error: " + failure.code() + " - " + failure.getMessage());
        err.println("Fix: " + failure.fix());
        return failure.exitCode();
    }

    private static ObjectNode envelope(JsonNode data) {
        ObjectNode envelope = Json.object().put("ok", true);
        envelope.set("data", data);
        return envelope;
    }
}
