package com.aether.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ScopeType;

import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

@Command(
        name = "aether",
        mixinStandardHelpOptions = true,
        versionProvider = BuildVersion.class,
        description = "Operate an Aether Gateway through its admin API.",
        subcommands = {
                CommandLine.HelpCommand.class,
                KeysCommands.class,
                CredentialsCommands.class,
                RoutesCommands.class,
                CostCommands.class,
                EvalCommands.class,
                TailCommand.class,
                ReceiptCommands.class,
                ClaudeCodeCommands.class,
                SetupCommands.class
},
        footerHeading = "%nConfiguration (flags > environment > config file > defaults):%n",
        footer = {
                "  --url / AETHER_URL / url=...           gateway base URL (default http://localhost:8080)",
                "  AETHER_ADMIN_TOKEN / admin_token=...   admin key sent as X-Aether-Admin-Key",
                "  Config file: $XDG_CONFIG_HOME/aether/config (default ~/.config/aether/config)",
                "",
                "Exit codes:",
                "  0   success",
                "  1   the gateway refused the operation (not found, bad request)",
                "  2   invalid usage",
                "  75  temporary failure: gateway unreachable or 5xx, retry may help",
                "  77  admin key rejected (401/403)",
                "  78  configuration missing or unreadable",
                "",
                "Examples:",
                "  aether keys create --name ci --json | jq -r .data.rawKey",
                "  aether cost report --since 7d --group-by model",
                "  aether receipt verify \"$RECEIPT_HEADER\"",
                "  aether setup claude-code --key \"$AETHER_API_KEY\" --dry-run"})
public final class Aether implements Runnable {

    @Option(names = "--url", scope = ScopeType.INHERIT, paramLabel = "URL", description = "Gateway base URL.")
    String url;

    @Option(names = "--json", scope = ScopeType.INHERIT, description = "Structured JSON on stdout.")
    boolean json;

    @Option(names = "--plain", scope = ScopeType.INHERIT, description = "Stable tab-separated output, no header.")
    boolean plain;

    private final Environment environment;
    private final PrintStream out;
    private final PrintStream err;

    private Aether(Environment environment, PrintStream out, PrintStream err) {
        this.environment = environment;
        this.out = out;
        this.err = err;
    }

    Environment environment() {
        return environment;
    }

    PrintStream out() {
        return out;
    }

    PrintStream err() {
        return err;
    }

    @Override
    public void run() {
        new CommandLine(this).usage(out);
    }

    public static int run(String[] args, Environment environment, PrintStream out, PrintStream err) {
        CommandLine commandLine = new CommandLine(new Aether(environment, out, err));
        commandLine.setOut(new PrintWriter(out, true, StandardCharsets.UTF_8));
        commandLine.setErr(new PrintWriter(err, true, StandardCharsets.UTF_8));
        int exit = commandLine.execute(args);
        out.flush();
        err.flush();
        return exit;
    }
}
