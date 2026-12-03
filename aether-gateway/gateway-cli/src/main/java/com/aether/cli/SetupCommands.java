package com.aether.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Optional;

@Command(name = "setup", description = "Point an AI client at the gateway.",
        subcommands = {SetupCommands.ClaudeCode.class, SetupCommands.OpenAiSdk.class, SetupCommands.Aider.class})
final class SetupCommands {

    @Command(name = "claude-code", description = {
            "Write ANTHROPIC_BASE_URL and ANTHROPIC_AUTH_TOKEN into Claude Code's settings.json env block,",
            "merging with existing settings. Claude Code then sends /v1/messages through the gateway."})
    static final class ClaudeCode extends ClaudeCodeCommands.Setup {
    }

    record Variable(String name, String value) {
    }

    record EnvClient(String label, String keyName, String baseUrlVariable, String hint) {

        List<Variable> variables(String url, String key) {
            return List.of(new Variable(baseUrlVariable, url + "/v1"), new Variable("OPENAI_API_KEY", key));
        }
    }

    abstract static class EnvSetup extends Leaf {
        @Option(names = "--key", paramLabel = "API_KEY", description = "Gateway API key for the client. Default: $AETHER_API_KEY.")
        String key;

        @Option(names = "--gateway-url", paramLabel = "URL", description = "Gateway base URL. Default: the configured aether URL.")
        String gatewayUrl;

        @Option(names = "--shell", paramLabel = "SHELL", description = "bash, zsh, fish or powershell. Default: from $SHELL, else bash.")
        Shell shell;

        abstract EnvClient client();

        @Override
        protected int execute(Context context) {
            EnvClient client = client();
            String token = GatewayTarget.key(key, context, client.label(), client.keyName());
            String url = GatewayTarget.url(gatewayUrl, context);
            Shell target = Optional.ofNullable(shell).orElseGet(() -> Shell.of(context.environment()));
            List<Variable> variables = client.variables(url, token);
            ObjectNode data = Json.object().put("shell", target.name());
            ObjectNode values = data.putObject("variables");
            variables.forEach(variable -> values.put(variable.name(), variable.value()));
            Table table = Table.of(List.of(), variables.stream().map(variable -> List.of(target.export(variable.name(), variable.value()))).toList());
            context.output().result(Output.Result.of(data, table));
            context.output().note(client.label() + " will send " + url + "/v1/chat/completions through the gateway once these are set in its shell. " + client.hint());
            return 0;
        }
    }

    @Command(name = "openai-sdk", description = {
            "Print OPENAI_BASE_URL and OPENAI_API_KEY exports for the OpenAI SDKs and tools built on them.",
            "They then send /v1/chat/completions through the gateway."})
    static final class OpenAiSdk extends EnvSetup {
        @Override
        EnvClient client() {
            return new EnvClient("The OpenAI SDK", "openai-sdk", "OPENAI_BASE_URL",
                    "Use a route alias from routing.yaml as the model.");
        }
    }

    @Command(name = "aider", description = {
            "Print OPENAI_API_BASE and OPENAI_API_KEY exports for Aider.",
            "Aider then sends /v1/chat/completions through the gateway."})
    static final class Aider extends EnvSetup {
        @Override
        EnvClient client() {
            return new EnvClient("Aider", "aider", "OPENAI_API_BASE",
                    "Run aider with --model openai/<route-alias>.");
        }
    }
}
