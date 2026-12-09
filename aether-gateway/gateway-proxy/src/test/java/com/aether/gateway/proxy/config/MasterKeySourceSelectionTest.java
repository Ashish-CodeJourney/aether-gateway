package com.aether.gateway.proxy.config;

import com.aether.gateway.providers.masterkey.AwsKmsMasterKeySource;
import com.aether.gateway.providers.masterkey.FileMasterKeySource;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MasterKeySourceSelectionTest {

    private static MasterKeySourceSelection.Settings settings(String source, String key, String file, String wrapped, String region) {
        return new MasterKeySourceSelection.Settings(source, key, file, wrapped, region, null, null);
    }

    @Test
    void byDefaultTheKeyComesFromTheEnvironmentSetting() {
        assertThat(MasterKeySourceSelection.select(settings("", "a2V5", null, null, null), Map.of(), Path.of("/")).currentKey())
                .contains("a2V5");
        assertThat(MasterKeySourceSelection.select(settings("env", "", null, null, null), Map.of(), Path.of("/")).currentKey())
                .isEmpty();
    }

    @Test
    void aFileSourceNeedsAPath() {
        assertThat(MasterKeySourceSelection.select(settings("file", null, "/run/secrets/aether", null, null), Map.of(), Path.of("/")))
                .isInstanceOf(FileMasterKeySource.class);
        assertThatThrownBy(() -> MasterKeySourceSelection.select(settings("file", null, "", null, null), Map.of(), Path.of("/")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("AETHER_CREDENTIALS_MASTER_KEY_FILE");
    }

    @Test
    void anAwsKmsSourceNeedsTheWrappedKeyAndARegion() {
        assertThat(MasterKeySourceSelection.select(settings("aws-kms", null, null, "d3JhcHBlZA==", "eu-west-1"), Map.of(), Path.of("/")))
                .isInstanceOf(AwsKmsMasterKeySource.class);
        assertThatThrownBy(() -> MasterKeySourceSelection.select(settings("aws-kms", null, null, null, "eu-west-1"), Map.of(), Path.of("/")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("AETHER_CREDENTIALS_KMS_WRAPPED_MASTER_KEY");
        assertThatThrownBy(() -> MasterKeySourceSelection.select(settings("aws-kms", null, null, "d3JhcHBlZA==", ""), Map.of(), Path.of("/")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("AETHER_CREDENTIALS_KMS_REGION");
    }

    @Test
    void anUnknownSourceIsRefusedListingTheChoices() {
        assertThatThrownBy(() -> MasterKeySourceSelection.select(settings("vault", null, null, null, null), Map.of(), Path.of("/")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("env, file, aws-kms");
    }
}
