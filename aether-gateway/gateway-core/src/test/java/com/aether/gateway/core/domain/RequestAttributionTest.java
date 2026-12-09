package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RequestAttributionTest {

    @Test
    void absentHeadersAttributeNothing() {
        assertThat(RequestAttribution.fromHeaders(null, null)).isEqualTo(RequestAttribution.NONE);
    }

    @Test
    void headerValuesAreKeptTrimmed() {
        RequestAttribution attribution = RequestAttribution.fromHeaders(" acme-corp ", "doc.summary:v2");

        assertThat(attribution.customerId()).isEqualTo("acme-corp");
        assertThat(attribution.featureId()).isEqualTo("doc.summary:v2");
    }

    @Test
    void eitherHeaderMayBeSentAlone() {
        assertThat(RequestAttribution.fromHeaders(null, "search").customerId()).isNull();
        assertThat(RequestAttribution.fromHeaders("acme", null).featureId()).isNull();
    }

    @Test
    void malformedValuesAreRejectedNamingTheHeader() {
        List.of("", "  ", "has space", "semi;colon", "quote\"d", "slash/ed").forEach(value -> {
            assertThatThrownBy(() -> RequestAttribution.fromHeaders(value, null))
                    .isInstanceOf(InvalidAttributionException.class)
                    .hasMessageContaining("X-Aether-Customer-Id");
            assertThatThrownBy(() -> RequestAttribution.fromHeaders(null, value))
                    .isInstanceOf(InvalidAttributionException.class)
                    .hasMessageContaining("X-Aether-Feature-Id");
        });
    }

    @Test
    void valuesAreBoundedInLength() {
        String atLimit = "a".repeat(RequestAttribution.MAX_LENGTH);

        assertThat(RequestAttribution.fromHeaders(atLimit, null).customerId()).isEqualTo(atLimit);
        assertThatThrownBy(() -> RequestAttribution.fromHeaders(atLimit + "a", null))
                .isInstanceOf(InvalidAttributionException.class);
    }

    @Test
    void theCallingKeyTravelsWithTheAttributionSoProvidersCanPickItsOwnCredential() {
        RequestAttribution attributed = RequestAttribution.fromHeaders("acme", "search").forApiKey("key-1");

        assertThat(attributed.apiKeyId()).isEqualTo("key-1");
        assertThat(attributed.customerId()).isEqualTo("acme");
        assertThat(attributed.featureId()).isEqualTo("search");
        assertThat(RequestAttribution.NONE.apiKeyId()).isNull();
    }
}
