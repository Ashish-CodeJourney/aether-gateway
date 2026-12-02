package com.aether.gateway.proxy.config;

import com.aether.gateway.router.routing.SsrfProtectionException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VertexTokenUriValidatorTest {

    private final VertexTokenUriValidator validator = VertexTokenUriValidator.defaults();

    @Test
    void acceptsTheStandardGoogleTokenUri() {
        assertThatCode(() -> validator.validate("https://oauth2.googleapis.com/token"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsHttpEvenForTheAllowListedHost() {
        assertThatThrownBy(() -> validator.validate("http://oauth2.googleapis.com/token"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("https");
    }

    @Test
    void rejectsATokenUriThatPointsAtAPrivateAddress() {
        assertThatThrownBy(() -> validator.validate("https://127.0.0.1/token"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("127.0.0.1");
    }

    @Test
    void rejectsAHostOutsideTheAllowListEvenWhenPublic() {
        assertThatThrownBy(() -> validator.validate("https://example.com/token"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("allow-listed")
                .hasMessageContaining("example.com");
    }

    @Test
    void acceptsAnExtraHostWhenConfigured() {
        var withExtra = new VertexTokenUriValidator(List.of("oauth2.googleapis.com", "tokens.example.com"));

        assertThatCode(() -> withExtra.validate("https://tokens.example.com/token"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsAnUnparseableTokenUri() {
        assertThatThrownBy(() -> validator.validate("not a url"))
                .isInstanceOf(SsrfProtectionException.class);
    }
}
