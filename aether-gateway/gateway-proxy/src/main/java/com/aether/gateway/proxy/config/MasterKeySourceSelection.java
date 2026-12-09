package com.aether.gateway.proxy.config;

import com.aether.gateway.core.port.MasterKeySource;
import com.aether.gateway.providers.cloudauth.AwsDefaultCredentialChain;
import com.aether.gateway.providers.masterkey.AwsKmsMasterKeySource;
import com.aether.gateway.providers.masterkey.FileMasterKeySource;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/** Issue #115: picks the credential master-key source named by {@code aether.credentials.master-key-source}. */
final class MasterKeySourceSelection {

    record Settings(String source, String masterKey, String masterKeyFile, String kmsWrappedMasterKey, String kmsRegion,
                    String kmsKeyId, String kmsEndpoint) {
        @Override
        public String toString() {
            return "Settings[source=" + source + "]";
        }
    }

    private static final Duration KMS_TIMEOUT = Duration.ofSeconds(10);

    private MasterKeySourceSelection() {
    }

    static MasterKeySource select(Settings settings, Map<String, String> env, Path home) {
        String source = blank(settings.source()) ? "env" : settings.source().strip();
        return switch (source) {
            case "env" -> {
                Optional<String> key = blank(settings.masterKey()) ? Optional.empty() : Optional.of(settings.masterKey());
                yield () -> key;
            }
            case "file" -> new FileMasterKeySource(Path.of(required(settings.masterKeyFile(), "AETHER_CREDENTIALS_MASTER_KEY_FILE")));
            case "aws-kms" -> new AwsKmsMasterKeySource(new AwsKmsMasterKeySource.Settings(
                    blank(settings.kmsEndpoint()) ? null : URI.create(settings.kmsEndpoint()),
                    required(settings.kmsRegion(), "AETHER_CREDENTIALS_KMS_REGION"),
                    required(settings.kmsWrappedMasterKey(), "AETHER_CREDENTIALS_KMS_WRAPPED_MASTER_KEY"),
                    settings.kmsKeyId()),
                    AwsDefaultCredentialChain.standard(env, home, Clock.systemUTC()), KMS_TIMEOUT, Clock.systemUTC());
            default -> throw new IllegalArgumentException("Unknown credential master-key source '" + source
                    + "'; choose one of env, file, aws-kms");
        };
    }

    private static String required(String value, String setting) {
        if (blank(value)) {
            throw new IllegalArgumentException(setting + " is required for this credential master-key source");
        }
        return value.strip();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
