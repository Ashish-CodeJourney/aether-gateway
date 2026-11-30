package com.aether.cli;

import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.Spec;

import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

abstract class Leaf implements Callable<Integer> {

    @Spec
    CommandSpec spec;

    protected abstract int execute(Context context);

    @Override
    public final Integer call() {
        Aether root = (Aether) spec.root().userObject();
        Output output = new Output(
                Output.choose(flag("--json"), flag("--plain"), root.environment().interactive()),
                root.out(), root.err());
        try {
            return execute(new Context(root.environment(), output, Optional.ofNullable(stringOption("--url"))));
        } catch (CliException failure) {
            return output.failure(failure);
        }
    }

    private Stream<CommandSpec> lineage() {
        return Stream.iterate(spec, s -> s != null, CommandSpec::parent);
    }

    private boolean flag(String name) {
        return lineage().map(s -> s.findOption(name)).anyMatch(o -> o != null && Boolean.TRUE.equals(o.getValue()));
    }

    private String stringOption(String name) {
        return lineage().map(s -> s.findOption(name))
                .filter(o -> o != null && o.getValue() != null)
                .map(OptionSpec::getValue)
                .map(String::valueOf)
                .findFirst()
                .orElse(null);
    }

    record Context(Environment environment, Output output, Optional<String> urlFlag) {

        Settings settings() {
            return Settings.resolve(urlFlag, environment);
        }

        AdminClient admin() {
            Settings settings = settings();
            return new AdminClient(settings.url(), settings.requireAdminToken());
        }
    }
}
