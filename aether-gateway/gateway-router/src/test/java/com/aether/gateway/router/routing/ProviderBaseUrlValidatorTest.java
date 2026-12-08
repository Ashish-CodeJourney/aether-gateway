package com.aether.gateway.router.routing;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProviderBaseUrlValidatorTest {

    private final ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator();

    @Test
    void rejectsABaseUrlHostThatIsALiteralPrivateIpAddress() {
        assertThatThrownBy(() -> validator.validate("evil", "http://10.0.0.5:8080"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("evil")
                .hasMessageContaining("10.0.0.5");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "http://169.254.169.254/latest/meta-data/",
            "http://169.254.170.2/v2/credentials/abc",
            "http://169.254.170.23/v1/credentials",
            "http://[fd00:ec2::254]/latest/meta-data/",
            "http://[fd00:ec2::23]/v1/credentials"})
    void stillRejectsCloudCredentialMetadataAddressesAsProviderBaseUrls(String metadataUrl) {
        assertThatThrownBy(() -> validator.validate("bedrock-via-metadata", metadataUrl))
                .isInstanceOf(SsrfProtectionException.class);
    }

    @Test
    void rejectsLoopback() {
        assertThatThrownBy(() -> validator.validate("evil", "http://127.0.0.1:8080"))
                .isInstanceOf(SsrfProtectionException.class);
    }

    @Test
    void allowsAGenuinelyPublicLiteralIpAddress() {
        assertThatCode(() -> validator.validate("real-provider", "https://8.8.8.8"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsAnUnparseableUrl() {
        assertThatThrownBy(() -> validator.validate("broken", "not a url"))
                .isInstanceOf(SsrfProtectionException.class);
    }
}
