package com.aether.cli;

import picocli.CommandLine.Command;

@Command(name = "setup", description = "Point an AI client at the gateway.",
        subcommands = SetupCommands.ClaudeCode.class)
final class SetupCommands {

    @Command(name = "claude-code", description = {
            "Write ANTHROPIC_BASE_URL and ANTHROPIC_AUTH_TOKEN into Claude Code's settings.json env block,",
            "merging with existing settings. Claude Code then sends /v1/messages through the gateway."})
    static final class ClaudeCode extends ClaudeCodeCommands.Setup {
    }
}
