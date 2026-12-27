package com.aether.gateway.router.routing;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Map;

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

    @Test
    void aListedHostNameIsAcceptedEvenWhenItDoesNotResolveYet() {
        ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator(
                AllowedProviderHosts.parse("ollama"), host -> {
                    throw new UnknownHostException(host);
                });

        assertThatCode(() -> validator.validate("local", "http://ollama:11434")).doesNotThrowAnyException();
    }

    @Test
    void aListedHostNameIsAcceptedWhateverPrivateAddressItResolvesTo() {
        ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator(
                AllowedProviderHosts.parse("ollama"),
                resolving(Map.of("ollama", new String[] {"172.18.0.4", "fd12:3456::4"})));

        assertThatCode(() -> validator.validate("local", "http://ollama:11434")).doesNotThrowAnyException();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"169.254.169.254", "169.254.170.2", "fe80::1", "fd00:ec2::254"})
    void aListedHostNameThatResolvesToALinkLocalOrMetadataAddressIsRejected(String metadataAddress) {
        ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator(
                AllowedProviderHosts.parse("ollama"),
                resolving(Map.of("ollama", new String[] {"172.18.0.4", metadataAddress})));

        assertThatThrownBy(() -> validator.validate("local", "http://ollama:11434"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("local")
                .hasMessageContaining(literal(metadataAddress).getHostAddress())
                .hasMessageContaining("cannot be allow-listed");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "0.0.0.0/0,        http://169.254.169.254/latest/meta-data/",
            "169.254.0.0/16,   http://169.254.169.254/latest/meta-data/",
            "169.254.169.254,  http://169.254.169.254/latest/meta-data/",
            "169.254.0.0/16,   http://169.254.170.2/v2/credentials/abc",
            "::/0,             http://[fd00:ec2::254]/latest/meta-data/",
            "fd00:ec2::254,    http://[fd00:ec2::254]/latest/meta-data/",
            "fd00::/8,         http://[fd00:ec2::23]/v1/credentials",
            "fe80::/10,        http://[fe80::1]:11434"})
    void noListedAddressOrRangeOpensALinkLocalOrMetadataAddress(String entry, String url) {
        assertThatThrownBy(() -> new ProviderBaseUrlValidator(AllowedProviderHosts.parse(entry)).validate("metadata", url))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("cannot be allow-listed")
                .hasMessageNotContaining("list its host");
    }

    @Test
    void aRangeThatCoversEverythingStillOpensOrdinaryPrivateAddresses() {
        ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator(AllowedProviderHosts.parse("0.0.0.0/0,::/0"));

        assertThatCode(() -> validator.validate("local", "http://10.0.0.5:8000/v1")).doesNotThrowAnyException();
        assertThatCode(() -> validator.validate("local", "http://[::1]:11434")).doesNotThrowAnyException();
    }

    @Test
    void aHostResolvingToAnAllowedAddressAndAMetadataAddressIsRejected() {
        ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator(
                AllowedProviderHosts.parse("10.0.0.0/8,169.254.0.0/16"),
                resolving(Map.of("vllm.internal", new String[] {"10.0.0.5", "169.254.169.254"})));

        assertThatThrownBy(() -> validator.validate("local", "http://vllm.internal:8000/v1"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("169.254.169.254")
                .hasMessageContaining("cannot be allow-listed");
    }

    @Test
    void aMetadataAddressRejectedWithNoProviderAllowListSaysNothingAboutAllowListing() {
        assertThatThrownBy(() -> validator.validate("vertex token endpoint", "http://169.254.169.254/token"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageNotContaining("allow-list");
    }

    @Test
    void aListedHostNameMatchesWhateverItsCase() {
        ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator(AllowedProviderHosts.parse(" Host.Docker.Internal "));

        assertThatCode(() -> validator.validate("local", "http://HOST.docker.internal:11434")).doesNotThrowAnyException();
    }

    @Test
    void anUnlistedPrivateHostIsStillRejectedWhenOtherHostsAreListed() {
        ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator(
                AllowedProviderHosts.parse("ollama,192.168.0.0/16"),
                resolving(Map.of("vllm", new String[] {"10.0.0.7"})));

        assertThatThrownBy(() -> validator.validate("internal", "http://vllm:8000/v1"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("10.0.0.7");
        assertThatThrownBy(() -> validator.validate("metadata", "http://169.254.169.254/latest/meta-data/"))
                .isInstanceOf(SsrfProtectionException.class);
    }

    @Test
    void aListedHostNameDoesNotVouchForAnotherNameAtTheSameAddress() {
        ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator(
                AllowedProviderHosts.parse("ollama"),
                resolving(Map.of("ollama", new String[] {"10.0.0.5"}, "other", new String[] {"10.0.0.5"})));

        assertThatThrownBy(() -> validator.validate("internal", "http://other:11434"))
                .isInstanceOf(SsrfProtectionException.class);
    }

    @Test
    void aListedIpAddressPermitsOnlyThatAddress() {
        ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator(AllowedProviderHosts.parse("10.0.0.5"));

        assertThatCode(() -> validator.validate("local", "http://10.0.0.5:8080")).doesNotThrowAnyException();
        assertThatThrownBy(() -> validator.validate("neighbour", "http://10.0.0.6:8080"))
                .isInstanceOf(SsrfProtectionException.class);
    }

    @Test
    void aListedCidrRangePermitsPrivateAddressesInsideItOnly() {
        ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator(AllowedProviderHosts.parse("10.20.0.0/16"));

        assertThatCode(() -> validator.validate("local", "http://10.20.3.4:8000/v1")).doesNotThrowAnyException();
        assertThatThrownBy(() -> validator.validate("outside", "http://10.21.0.1:8000/v1"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("10.21.0.1");
    }

    @Test
    void aHostNameResolvingInsideAListedRangeIsPermitted() {
        ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator(
                AllowedProviderHosts.parse("10.20.0.0/16"),
                resolving(Map.of("vllm.internal", new String[] {"10.20.3.4", "10.20.3.5"})));

        assertThatCode(() -> validator.validate("local", "http://vllm.internal:8000/v1")).doesNotThrowAnyException();
    }

    @Test
    void everyPrivateAddressAHostResolvesToMustBeInsideAListedRange() {
        ProviderBaseUrlValidator validator = new ProviderBaseUrlValidator(
                AllowedProviderHosts.parse("10.20.0.0/16"),
                resolving(Map.of("vllm.internal", new String[] {"10.20.3.4", "192.168.1.9"})));

        assertThatThrownBy(() -> validator.validate("local", "http://vllm.internal:8000/v1"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("192.168.1.9");
    }

    @Test
    void aHostResolvingToBothPublicAndPrivateAddressesIsRejectedUnlessThePrivateOneIsListed() {
        ProviderBaseUrlValidator.HostResolver resolver =
                resolving(Map.of("split.example", new String[] {"8.8.8.8", "10.0.0.5"}));

        assertThatThrownBy(() -> new ProviderBaseUrlValidator(AllowedProviderHosts.NONE, resolver)
                .validate("split", "https://split.example"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("10.0.0.5");
        assertThatThrownBy(() -> new ProviderBaseUrlValidator(AllowedProviderHosts.parse("192.168.0.0/16"), resolver)
                .validate("split", "https://split.example"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("10.0.0.5");
        assertThatCode(() -> new ProviderBaseUrlValidator(AllowedProviderHosts.parse("10.0.0.0/8"), resolver)
                .validate("split", "https://split.example"))
                .doesNotThrowAnyException();
    }

    @Test
    void theIpv6LoopbackIsRejectedUnlessListed() {
        assertThatThrownBy(() -> validator.validate("local", "http://[::1]:11434"))
                .isInstanceOf(SsrfProtectionException.class);
        assertThatThrownBy(() -> new ProviderBaseUrlValidator(AllowedProviderHosts.parse("127.0.0.0/8"))
                .validate("local", "http://[::1]:11434"))
                .isInstanceOf(SsrfProtectionException.class);

        for (String entry : new String[] {"::1", "[::1]", "::1/128"}) {
            assertThatCode(() -> new ProviderBaseUrlValidator(AllowedProviderHosts.parse(entry))
                    .validate("local", "http://[::1]:11434"))
                    .as("allow-list entry %s", entry)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void aRejectedProviderHostIsToldWhichSettingWouldAllowIt() {
        assertThatThrownBy(() -> new ProviderBaseUrlValidator(AllowedProviderHosts.NONE)
                .validate("local", "http://127.0.0.1:11434"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("aether.security.allowed-provider-hosts")
                .hasMessageContaining("AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS");
    }

    @Test
    void aRejectedProviderHostIsToldWhyInPlainWordsAndWhereToReadMore() {
        assertThatThrownBy(() -> new ProviderBaseUrlValidator(AllowedProviderHosts.NONE)
                .validate("ollama", "http://127.0.0.1:11434"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessage("Provider 'ollama' base URL resolves to a private/reserved address (127.0.0.1), "
                        + "which is refused by default; if this is a self-hosted provider you trust, list its host in "
                        + "aether.security.allowed-provider-hosts (AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS). See "
                        + "https://ashish-codejourney.github.io/aether-gateway/docs/guides/providers/#self-hosted-models-ollama-vllm-and-others");
    }

    @Test
    void anAddressThatCanNeverBeAllowedSaysSoWithoutAnInternalId() {
        assertThatThrownBy(() -> new ProviderBaseUrlValidator(AllowedProviderHosts.parse("169.254.169.254"))
                .validate("metadata", "http://169.254.169.254/latest"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessage("Provider 'metadata' base URL resolves to a private/reserved address (169.254.169.254), "
                        + "which is refused; link-local and cloud metadata addresses cannot be allow-listed in "
                        + "aether.security.allowed-provider-hosts");
    }

    @Test
    void aCheckWithNoProviderAllowListSaysOnlyThatTheAddressIsRefused() {
        assertThatThrownBy(() -> validator.validate("azure token endpoint", "http://127.0.0.1:11434"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessage("Provider 'azure token endpoint' base URL resolves to a private/reserved address (127.0.0.1), "
                        + "which is refused");
    }

    @Test
    void aCheckWithNoProviderAllowListDoesNotPointAtTheProviderSetting() {
        assertThatThrownBy(() -> validator.validate("azure token endpoint", "http://127.0.0.1:11434"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageNotContaining("allowed-provider-hosts");
    }

    private static ProviderBaseUrlValidator.HostResolver resolving(Map<String, String[]> addressesByHost) {
        return host -> {
            String[] literals = addressesByHost.get(host);
            if (literals == null) {
                return InetAddress.getAllByName(host);
            }
            return Arrays.stream(literals).map(ProviderBaseUrlValidatorTest::literal).toArray(InetAddress[]::new);
        };
    }

    private static InetAddress literal(String address) {
        try {
            return InetAddress.getByName(address);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException(address, e);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.NullAndEmptySource
    @org.junit.jupiter.params.provider.ValueSource(strings = "  ")
    void aProviderWithNoBaseUrlAtAllIsRefusedWithAMessageNotANullPointerException(String baseUrl) {
        assertThatThrownBy(() -> new ProviderBaseUrlValidator().validate("nameless", baseUrl))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("Provider 'nameless' has no base URL");
    }

    @org.junit.jupiter.api.Test
    void aHostThatDoesNotResolveIsToldApartFromOneThatResolvesSomewhereForbidden() {
        ProviderBaseUrlValidator nothingResolves = new ProviderBaseUrlValidator(AllowedProviderHosts.NONE, host -> {
            throw new java.net.UnknownHostException(host);
        });

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> nothingResolves.validate("p", "https://nowhere.example.test/v1"))
                .isInstanceOf(UnresolvableProviderHostException.class)
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessage("Provider 'p' base URL host could not be resolved: nowhere.example.test");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new ProviderBaseUrlValidator().validate("p", "https://127.0.0.1/v1"))
                .isInstanceOf(SsrfProtectionException.class)
                .isNotInstanceOf(UnresolvableProviderHostException.class);
    }
}
