package com.aether.gateway.providers.bedrock;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SigV4SignerTest {

    private static final AwsCredentials EXAMPLE_CREDENTIALS =
            new AwsCredentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", null);
    private static final Instant SUITE_TIME = Instant.parse("2015-08-30T12:36:00Z");
    private static final SigV4Scope SUITE_SCOPE = new SigV4Scope("us-east-1", "service");

    private static SigV4Request suiteRequest(String method, String query) {
        return new SigV4Request(method, "example.amazonaws.com", "/", query, Map.of(), new byte[0]);
    }

    @Test
    void getVanillaProducesThePublishedCanonicalRequest() {
        assertThat(SigV4Signer.canonicalRequest(suiteRequest("GET", ""), SUITE_TIME, null)).isEqualTo("""
                GET
                /

                host:example.amazonaws.com
                x-amz-date:20150830T123600Z

                host;x-amz-date
                e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855""");
    }

    @Test
    void getVanillaProducesThePublishedStringToSign() {
        String canonical = SigV4Signer.canonicalRequest(suiteRequest("GET", ""), SUITE_TIME, null);

        assertThat(SigV4Signer.stringToSign(canonical, SUITE_SCOPE, SUITE_TIME)).isEqualTo("""
                AWS4-HMAC-SHA256
                20150830T123600Z
                20150830/us-east-1/service/aws4_request
                bb579772317eb040ac9ed261061d46c1f17a8133879d6129b6e1c25292927e63""");
    }

    @Test
    void getVanillaProducesThePublishedAuthorizationHeader() {
        Map<String, String> headers = SigV4Signer.sign(suiteRequest("GET", ""), EXAMPLE_CREDENTIALS, SUITE_SCOPE, SUITE_TIME);

        assertThat(headers).containsEntry("Authorization",
                "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, "
                        + "SignedHeaders=host;x-amz-date, "
                        + "Signature=5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31");
        assertThat(headers).containsEntry("X-Amz-Date", "20150830T123600Z");
        assertThat(headers).doesNotContainKey("X-Amz-Security-Token");
    }

    @Test
    void postVanillaProducesThePublishedSignature() {
        Map<String, String> headers = SigV4Signer.sign(suiteRequest("POST", ""), EXAMPLE_CREDENTIALS, SUITE_SCOPE, SUITE_TIME);

        assertThat(headers.get("Authorization"))
                .endsWith("Signature=5da7c1a2acd57cee7505fc6676e4e544621c30862966e37dddb68e92efbe5d6b");
    }

    @Test
    void getVanillaQueryOrderKeyCaseSortsQueryParametersByName() {
        Map<String, String> headers = SigV4Signer.sign(
                suiteRequest("GET", "Param2=value2&Param1=value1"), EXAMPLE_CREDENTIALS, SUITE_SCOPE, SUITE_TIME);

        assertThat(headers.get("Authorization"))
                .endsWith("Signature=b97d918cfa904a5beff61c982a1b6f458b799221646efd99d3219ec94cdf2500");
    }

    @Test
    void derivesThePublishedSigningKey() {
        byte[] key = SigV4Signer.signingKey(
                "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", SUITE_TIME, new SigV4Scope("us-east-1", "iam"));

        assertThat(HexFormat.of().formatHex(key)).isEqualTo("c4afb1cc5771d871763a393e44b703571b55cc28424d1a5e86da6ed3c154a4b9");
    }

    @Test
    void encodesAnAlreadyEncodedPathAgainForNonS3Services() {
        var request = new SigV4Request("POST", "bedrock-runtime.us-east-1.amazonaws.com",
                "/model/anthropic.claude-v2%3A1/invoke", "", Map.of(), new byte[0]);

        String canonical = SigV4Signer.canonicalRequest(request, SUITE_TIME, null);

        assertThat(canonical.lines().toList().get(1)).isEqualTo("/model/anthropic.claude-v2%253A1/invoke");
    }

    @Test
    void signsExtraHeadersInLowerCaseSortedOrderWithTrimmedValuesAndHashesTheBody() {
        var request = new SigV4Request("POST", "example.amazonaws.com", "/", "",
                Map.of("Content-Type", "  application/json "), "{}".getBytes(StandardCharsets.UTF_8));

        String canonical = SigV4Signer.canonicalRequest(request, SUITE_TIME, null);

        assertThat(canonical.lines().toList()).containsExactly(
                "POST",
                "/",
                "",
                "content-type:application/json",
                "host:example.amazonaws.com",
                "x-amz-date:20150830T123600Z",
                "",
                "content-type;host;x-amz-date",
                "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a");
    }

    @Test
    void signsTheSessionTokenOfTemporaryCredentials() {
        var temporary = new AwsCredentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", "session-token-value");

        Map<String, String> headers = SigV4Signer.sign(suiteRequest("GET", ""), temporary, SUITE_SCOPE, SUITE_TIME);

        assertThat(headers).containsEntry("X-Amz-Security-Token", "session-token-value");
        assertThat(headers.get("Authorization")).contains("SignedHeaders=host;x-amz-date;x-amz-security-token,");
        assertThat(SigV4Signer.canonicalRequest(suiteRequest("GET", ""), SUITE_TIME, "session-token-value"))
                .contains("x-amz-security-token:session-token-value\n");
    }

    @Test
    void treatsABlankSessionTokenAsLongTermCredentials() {
        var blankToken = new AwsCredentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", " ");

        Map<String, String> headers = SigV4Signer.sign(suiteRequest("GET", ""), blankToken, SUITE_SCOPE, SUITE_TIME);

        assertThat(headers).doesNotContainKey("X-Amz-Security-Token");
        assertThat(headers.get("Authorization"))
                .endsWith("Signature=5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31");
    }

    @Test
    void canonicalisesAnEmptyPathAsTheRoot() {
        var request = new SigV4Request("GET", "example.amazonaws.com", "", "", Map.of(), new byte[0]);

        assertThat(SigV4Signer.canonicalRequest(request, SUITE_TIME, null))
                .isEqualTo(SigV4Signer.canonicalRequest(suiteRequest("GET", ""), SUITE_TIME, null));
    }

    @Test
    void neverExposesTheSecretKeyOrSessionTokenInTheCredentialsString() {
        var temporary = new AwsCredentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", "session-token-value");

        assertThat(temporary.toString()).doesNotContain("wJalrXUtnFEMI").doesNotContain("session-token-value");
    }
}
