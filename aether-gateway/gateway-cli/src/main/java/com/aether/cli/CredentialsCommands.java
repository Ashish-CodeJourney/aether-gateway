package com.aether.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.StreamSupport;

/**
 * Issue #115: encrypted provider credentials. Secrets are read from a file
 * or stdin ({@code --secret-file -}), never from argv, and never printed.
 */
@Command(name = "credentials", description = "Manage encrypted provider credentials.",
        subcommands = {CredentialsCommands.ListCredentials.class, CredentialsCommands.CreateCredential.class,
                CredentialsCommands.RotateCredential.class, CredentialsCommands.DeleteCredential.class})
final class CredentialsCommands {

    private static final String PATH = "/admin/provider-credentials";

    static Table table(JsonNode credentials) {
        return Table.of(List.of("NAME", "MASTER KEY", "UPDATED"), StreamSupport.stream(credentials.spliterator(), false)
                .map(c -> List.of(Json.text(c, "name"), Json.text(c, "key_id"), Json.text(c, "updated_at"))).toList());
    }

    static String readSecret(String source) {
        String secret;
        try {
            secret = "-".equals(source)
                    ? new String(System.in.readAllBytes(), StandardCharsets.UTF_8)
                    : Files.readString(Path.of(source));
        } catch (IOException e) {
            throw new CliException("SECRET_UNREADABLE", "Cannot read the secret from " + source,
                    "Pass a readable file, or - to read stdin", CliException.USAGE);
        }
        String stripped = secret.strip();
        if (stripped.isEmpty()) {
            throw new CliException("SECRET_EMPTY", "The secret read from " + source + " is empty",
                    "Write the provider key to the file or pipe it on stdin", CliException.USAGE);
        }
        return stripped;
    }

    @Command(name = "list", description = "List stored provider credentials (names and master key ids only).")
    static final class ListCredentials extends Leaf {
        @Override
        protected int execute(Context context) {
            JsonNode credentials = context.admin().get(PATH);
            context.output().result(Output.Result.of(credentials, table(credentials)));
            return 0;
        }
    }

    @Command(name = "create", description = "Store a provider credential; the secret is read from --secret-file (- for stdin).")
    static final class CreateCredential extends Leaf {
        @Parameters(paramLabel = "NAME", description = "Credential name, referenced by credentialsRef in routing.yaml.")
        String name;

        @Option(names = "--secret-file", required = true, description = "File holding the provider key, or - to read stdin.")
        String secretFile;

        @Override
        protected int execute(Context context) {
            String secret = readSecret(secretFile);
            JsonNode created = context.admin().post(PATH, Json.object().put("name", name).put("secret", secret));
            context.output().result(Output.Result.of(created, table(Json.object().arrayNode().add(created)))
                    .withNote("Stored provider credential " + name));
            return 0;
        }
    }

    @Command(name = "rotate", description = "Replace a credential's secret; applies to the next request.")
    static final class RotateCredential extends Leaf {
        @Parameters(paramLabel = "NAME", description = "Credential name.")
        String name;

        @Option(names = "--secret-file", required = true, description = "File holding the new provider key, or - to read stdin.")
        String secretFile;

        @Override
        protected int execute(Context context) {
            String secret = readSecret(secretFile);
            JsonNode rotated = context.admin().put(PATH + "/" + name, Json.object().put("secret", secret));
            context.output().result(Output.Result.of(rotated, table(Json.object().arrayNode().add(rotated)))
                    .withNote("Rotated provider credential " + name));
            return 0;
        }
    }

    @Command(name = "delete", description = "Delete a stored provider credential.")
    static final class DeleteCredential extends Leaf {
        @Parameters(paramLabel = "NAME", description = "Credential name.")
        String name;

        @Override
        protected int execute(Context context) {
            context.admin().delete(PATH + "/" + name);
            context.output().result(Output.Result.of(Json.object().put("name", name).put("deleted", true), Table.single(name))
                    .withNote("Deleted provider credential " + name));
            return 0;
        }
    }
}
