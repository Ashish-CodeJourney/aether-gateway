package com.aether.gateway.providers.vertex;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TokenEndpointPolicyTest {

    private static final TokenEndpointPolicy GOOGLE_ONLY = TokenEndpointPolicy.defaults();

    @Test
    void acceptsGooglesStandardTokenEndpoint() {
        assertThatCode(() -> GOOGLE_ONLY.check("https://oauth2.googleapis.com/token")).doesNotThrowAnyException();
    }

    @Test
    void rejectsPlainHttp() {
        assertThatThrownBy(() -> GOOGLE_ONLY.check("http://oauth2.googleapis.com/token"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("https");
    }

    @Test
    void rejectsAHostThatIsNotAllowed() {
        assertThatThrownBy(() -> GOOGLE_ONLY.check("https://169.254.169.254/token"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("169.254.169.254")
                .hasMessageContaining("AETHER_VERTEX_TOKEN_HOSTS");
    }

    @Test
    void rejectsAnUnparseableUri() {
        assertThatThrownBy(() -> GOOGLE_ONLY.check("https://exa mple.com/token"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void acceptsAnExtraHostTheOperatorAllowed() {
        var policy = TokenEndpointPolicy.allowing(Set.of("oauth2.googleapis.com", "sts.example.com"));

        assertThatCode(() -> policy.check("https://sts.example.com/v1/token")).doesNotThrowAnyException();
    }

    @Test
    void readsExtraHostsFromACommaSeparatedSetting() {
        var policy = TokenEndpointPolicy.fromSetting(" sts.example.com , other.example.com ");

        assertThatCode(() -> policy.check("https://other.example.com/token")).doesNotThrowAnyException();
        assertThatCode(() -> policy.check("https://oauth2.googleapis.com/token")).doesNotThrowAnyException();
    }

    @Test
    void aBlankSettingMeansGoogleOnly() {
        var policy = TokenEndpointPolicy.fromSetting("  ");

        assertThatThrownBy(() -> policy.check("https://sts.example.com/token")).isInstanceOf(IllegalArgumentException.class);
    }
}
