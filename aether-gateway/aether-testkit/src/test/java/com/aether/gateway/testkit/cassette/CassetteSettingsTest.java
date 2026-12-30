package com.aether.gateway.testkit.cassette;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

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

    @ParameterizedTest
    @CsvSource({
            "clients.zebra-crossing.key, clients.[SECRET].key",
            "app.api-keys.sk-live-abcdefghij0123456789XYZ, app.api-keys.[SECRET]",
            "app.api-keys[sk-live-abcdefghij0123456789XYZ].owner, app.api-keys[[SECRET]].owner",
            "app.ghp_abcdefghijklmnopqrstuvwxyz0123456789AB.name, app.[SECRET].name",
            "app.okapi-wandering-97531.name, app.[SECRET].name"})
    void aSettingThatHasASecretInItsNameIsNamedWithoutIt(String setting, String written) {
        Redaction redaction = Redaction.defaults().secretOf(setting, "zebra-crossing").secrets("the-okapi-wandering-97531-lantern");
        record(redaction, "hello zebra-crossing");

        assertThat(Cassette.parse(store.read("settings").orElseThrow()).maskedSettings()).containsExactly(written);
        assertThatThrownBy(() -> session(CassetteMode.REPLAY, redaction).chat("primary", ask("goodbye zebra-crossing"), () -> answer("never")))
                .hasMessageContaining("masked as secrets: " + written + ". In this run: " + written + ".").message().doesNotContain(setting);
    }

    /** Whatever is added to the format is checked without anybody having to think of it. */
    @ParameterizedTest
    @ValueSource(strings = {"\"notes\":\"by zebra-crossing\"", "\"notes\":{\"by\":[{\"who\":\"zebra-crossing\"}]}", "\"zebra-crossing\":1", "\"count\":[1,998877665544]",
            "\"maskedSettings\":[\"app.zebra-crossing\"]", "\"by\":\"sk-live-abcdefghij0123456789XYZ\""})
    void theLastCheckSeesEveryFieldOfTheFile(String field) {
        Redaction redaction = Redaction.defaults().secrets("zebra-crossing", "998877665544");

        assertThat(redaction.leaksIn("{\"version\":2,\n" + field + ",\n\"interactions\":[]}")).singleElement().asString().startsWith("line 2: ");
        assertThat(redaction.leaksIn("{\"version\":2,\"format\":\"aether-cassette\",\"interactions\":[]}")).isEmpty();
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
