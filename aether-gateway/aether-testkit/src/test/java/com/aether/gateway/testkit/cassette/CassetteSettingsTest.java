package com.aether.gateway.testkit.cassette;

import org.junit.jupiter.api.Test;

import static com.aether.gateway.testkit.cassette.Recorded.answer;
import static com.aether.gateway.testkit.cassette.Recorded.ask;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A cassette names the settings whose values were masked in it, so that a mismatch on another machine can be understood. */
class CassetteSettingsTest {

    private final CassetteStore store = CassetteStore.inMemory();

    private CassetteSession session(CassetteMode mode, Redaction redaction) {
        return CassetteSession.builder().store(store).name("settings").mode(mode).redaction(redaction)
                .environment(RecordingEnvironment.of(property -> null, variable -> null)).open();
    }

    private void record(Redaction redaction, String question) {
        try (CassetteSession session = session(CassetteMode.RECORD, redaction)) {
            session.chat("primary", ask(question), () -> answer("fine"));
        }
    }

    @Test
    void onlyTheSettingsWhoseValuesWereFoundAreNamedAndNoValueIs() {
        record(Redaction.defaults().secretOf("crm.pin", "zebra-crossing").secretOf("db.password", "walrus-parade").secrets("gecko-marching"),
                "zebra-crossing and gecko-marching");

        String written = store.read("settings").orElseThrow();
        assertThat(Cassette.parse(written).maskedSettings()).containsExactly("crm.pin");
        assertThat(written).doesNotContain("zebra", "gecko", "walrus", "db.password");
    }

    @Test
    void aSettingThatHasASecretInItsNameIsNotNamed() {
        record(Redaction.defaults().secretOf("clients.zebra-crossing.key", "zebra-crossing"), "zebra-crossing");

        assertThat(Cassette.parse(store.read("settings").orElseThrow()).maskedSettings()).isEmpty();
    }

    @Test
    void theFirstFormatVersionHasNoSuchField() {
        assertThatThrownBy(() -> Cassette.parse("{\"version\":1,\"format\":\"aether-cassette\",\"maskedSettings\":[\"a\"],\"interactions\":[]}"))
                .isInstanceOf(CassetteFormatException.class).hasMessageContaining("maskedSettings");
    }

    @Test
    void aMismatchNamesTheSettingsMaskedOnEitherSide() {
        record(Redaction.defaults().secretOf("cache.key", "customer"), "hello customer");

        CassetteSession replay = session(CassetteMode.REPLAY, Redaction.defaults().secretOf("crm.pin", "visitor"));

        assertThatThrownBy(() -> replay.chat("primary", ask("goodbye visitor"), () -> answer("never"))).isInstanceOf(CassetteMismatchError.class)
                .hasMessageContaining("masked as secrets: cache.key. In this run: crm.pin.");
    }
}
