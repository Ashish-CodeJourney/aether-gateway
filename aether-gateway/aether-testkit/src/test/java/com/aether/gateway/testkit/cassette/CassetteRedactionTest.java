package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.testkit.StreamResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Redaction: what a recording masks before anything is written, and what makes it refuse to write at all. */
class CassetteRedactionTest {

    private static final String NAME = "refunds";
    private static final RecordingEnvironment DEVELOPER_MACHINE = RecordingEnvironment.of(key -> null, key -> null);
    private static final String API_KEY = "sk-proj-Zx9Qw7Er5Ty3Ui1Op0As8Df6Gh4Jk2Lz";
    private static final String INTERNAL_TOKEN = "hunter2-internal-token";

    private static <T> Supplier<T> neverLive() {
        return () -> {
            throw new AssertionError("replay must never call the provider");
        };
    }

    private static CassetteSession recording(CassetteStore store, Redaction redaction) {
        return CassetteSession.builder().store(store).name(NAME).mode(CassetteMode.RECORD).environment(DEVELOPER_MACHINE).redaction(redaction).open();
    }

    private static CassetteSession replaying(CassetteStore store, Redaction redaction) {
        return CassetteSession.builder().store(store).name(NAME).redaction(redaction).open();
    }

    private static String record(Redaction redaction, ChatCompletionRequest request, String reply) {
        CassetteStore store = CassetteStore.inMemory();
        try (CassetteSession session = recording(store, redaction)) {
            session.chat("primary", request, () -> Recorded.answer(reply));
        }
        return store.read(NAME).orElseThrow();
    }

    @Test
    void keysTokensConfiguredSecretsAndPersonalDataAreMaskedBeforeAnythingIsWritten() {
        ChatCompletionRequest request = new ChatCompletionRequest("gpt-4o", List.of(
                new ChatMessage("system", "Call the billing API with Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiI0MiJ9.c2lnbmF0dXJlLXZhbHVl"
                        + " or the key " + API_KEY + ". The back office password is " + INTERNAL_TOKEN + "."),
                new ChatMessage("user", "I am alice@example.com, phone +44 20 7946 0958, card 4111 1111 1111 1111. Can I get a refund?")), false);

        String cassette = record(Redaction.defaults().secrets(INTERNAL_TOKEN), request,
                "Refund approved for alice@example.com. We will not use " + INTERNAL_TOKEN + ".");

        assertThat(cassette)
                .doesNotContain("alice@example.com").doesNotContain("7946").doesNotContain("4111")
                .doesNotContain(API_KEY).doesNotContain("eyJhbGciOiJIUzI1NiJ9").doesNotContain(INTERNAL_TOKEN)
                .contains("\"content\": \"I am [EMAIL_1], phone [PHONE_1], card [CREDIT_CARD_1]. Can I get a refund?\"")
                .contains("Authorization: [SECRET_1] or the key [SECRET_2]. The back office password is [SECRET_3].")
                .contains("\"content\": \"Refund approved for [EMAIL_1]. We will not use [SECRET_3].\"");
    }

    @Test
    void aRequestWithMaskedValuesStillFindsItsRecordingOnReplay() {
        CassetteStore store = CassetteStore.inMemory();
        ChatCompletionRequest fromAlice = Recorded.ask("I am alice@example.com. Can I get a refund?");
        try (CassetteSession session = recording(store, Redaction.defaults())) {
            session.chat("primary", fromAlice, () -> Recorded.answer("Refund approved for alice@example.com."));
        }

        CassetteSession replay = replaying(store, Redaction.defaults());

        assertThat(replay.chat("primary", fromAlice, neverLive())).isEqualTo(Recorded.answer("Refund approved for [EMAIL_1]."));
        assertThatThrownBy(() -> replay.chat("primary", Recorded.ask("I am alice@example.com. Can I get a refund now?"), neverLive()))
                .isInstanceOf(CassetteMismatchError.class)
                .hasMessageContaining("recorded: \"I am [EMAIL_1]. Can I get a refund?\"")
                .hasMessageContaining("received: \"I am [EMAIL_1]. Can I get a refund now?\"");
    }

    @Test
    void aCustomMatcherComparesTheReceivedRequestAsARecordingWouldHoldIt() {
        CassetteStore store = CassetteStore.inMemory();
        ChatCompletionRequest fromAlice = Recorded.ask("I am alice@example.com. Can I get a refund?");
        try (CassetteSession session = recording(store, Redaction.defaults())) {
            session.chat("primary", fromAlice, () -> Recorded.answer("Refund approved."));
        }
        List<String> seen = new ArrayList<>();
        CassetteSession replay = CassetteSession.builder().store(store).name(NAME)
                .matching(MatchRules.defaults().using((recorded, received) -> {
                    seen.add(received.messages().get(0).content());
                    return recorded.messages().equals(received.messages());
                }))
                .open();

        assertThat(replay.chat("primary", fromAlice, neverLive())).isEqualTo(Recorded.answer("Refund approved."));
        assertThat(seen).containsExactly("I am [EMAIL_1]. Can I get a refund?");
    }

    @Test
    void aValueTheProviderStreamedInPiecesIsMaskedAcrossTheChunks() {
        CassetteStore store = CassetteStore.inMemory();
        List<StreamChunk> chunks = List.of(
                new StreamChunk("c1", 0, "Write to al", false),
                new StreamChunk("c1", 1, "ice@exam", false),
                new StreamChunk("c1", 2, "ple.com today.", false),
                new StreamChunk("c1", 3, null, false, List.of(new ToolCallDelta(0, "call_1", "send_mail", "{\"to\":\"bo")), null),
                new StreamChunk("c1", 4, null, false, List.of(new ToolCallDelta(0, null, null, "b@example.org\",\"key\":\"sk-proj-Zx9Qw7Er5Ty3")), null),
                new StreamChunk("c1", 5, null, false, List.of(new ToolCallDelta(0, null, null, "Ui1Op0As8Df6Gh4Jk2Lz\"}")), null),
                new StreamChunk("c1", 6, "", true, List.of(), "tool_calls"));
        RecordedInteraction.Stream live = new RecordedInteraction.Stream("primary", Recorded.askStreaming("Mail them"), chunks, new StreamEnd.Completed(), List.of());

        try (CassetteSession session = recording(store, Redaction.defaults())) {
            assertThat(StreamResult.of(session.stream("primary", live.request(), () -> new ReplayedStream(live, Optional.empty()))).text())
                    .startsWith("Write to alice@example.com today.");
        }

        String cassette = store.read(NAME).orElseThrow();
        assertThat(cassette).doesNotContain("ice@exam").doesNotContain("ple.com").doesNotContain("example.org").doesNotContain("Ui1Op0As8Df6Gh4Jk2Lz");
        RecordedInteraction.Stream stored = (RecordedInteraction.Stream) Cassette.parse(cassette).interactions().get(0);
        assertThat(stored.chunks().stream().limit(3).map(StreamChunk::deltaContent)).containsExactly("Write to [EMAIL_1]", "", " today.");
        assertThat(stored.chunks().stream().skip(3).limit(3).map(chunk -> chunk.toolCallDeltas().get(0).argumentsFragment()))
                .containsExactly("{\"to\":\"[EMAIL_2]", "\",\"key\":\"[SECRET_1]", "\"}");
    }

    @Test
    void excludedFieldsNeverReachTheFileAndDoNotTakePartInMatching() {
        CassetteStore store = CassetteStore.inMemory();
        Redaction redaction = Redaction.defaults()
                .excludeFields("request.messages[*].attachments[*].data", "response.id", "request.tools", "response.usage");
        ChatCompletionRequest withScan = new ChatCompletionRequest("gpt-4o",
                List.of(new ChatMessage("user", "What does this scan say?").withAttachments(
                        List.of(Attachment.inline(Attachment.Kind.IMAGE, "image/png", "c2NhbiBvZiBhIHBhc3Nwb3J0")))),
                false, null, List.of("{\"type\":\"function\",\"function\":{\"name\":\"internal_lookup\"}}"));
        try (CassetteSession session = recording(store, redaction)) {
            session.chat("primary", withScan, () -> Recorded.answer("It is a passport."));
        }

        String cassette = store.read(NAME).orElseThrow();

        assertThat(cassette)
                .doesNotContain("c2NhbiBvZiBhIHBhc3Nwb3J0").doesNotContain("chatcmpl-1").doesNotContain("internal_lookup").doesNotContain("usage")
                .contains("{ \"kind\": \"image\", \"mediaType\": \"image/png\", \"data\": \"[REDACTED]\" }")
                .contains("\"id\": \"[REDACTED]\"");
        assertThat(replaying(store, redaction).chat("primary", withScan, neverLive()))
                .isInstanceOfSatisfying(com.aether.gateway.core.domain.ProviderResponse.Completion.class, completion -> {
                    assertThat(completion.response().choices().get(0).message().content()).isEqualTo("It is a passport.");
                    assertThat(completion.response().id()).isEqualTo("[REDACTED]");
                    assertThat(completion.response().usage()).isNull();
                });
    }

    @Test
    void anExcludedFieldMustNameAPartOfAnInteraction() {
        assertThatThrownBy(() -> Redaction.defaults().excludeFields("messages[*].content"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("excludeFields(\"messages[*].content\") must start with one of request, response, error, chunks, "
                        + "as in request.messages[*].content.");
    }

    @Test
    void personalDataMaskingCanBeNarrowedOrSwitchedOffButKeysAreAlwaysMasked() {
        ChatCompletionRequest request = Recorded.ask("I am alice@example.com, phone +44 20 7946 0958, key " + API_KEY);

        String emailOnly = record(Redaction.defaults().pii(PiiCategory.EMAIL), request, "ok");
        String noPii = record(Redaction.defaults().withoutPii(), request, "ok");

        assertThat(emailOnly).contains("I am [EMAIL_1], phone +44 20 7946 0958, key [SECRET_1]");
        assertThat(noPii).contains("I am alice@example.com, phone +44 20 7946 0958, key [SECRET_1]");
    }

    @Test
    void aProjectsOwnIdentifiersCanBeMaskedWithAPattern() {
        String cassette = record(Redaction.defaults().pattern("CUSTOMER", Pattern.compile("cust_\\d+")),
                Recorded.ask("Refund cust_8841 and cust_9002, then email cust_8841"), "Done for cust_9002");

        assertThat(cassette)
                .contains("Refund [CUSTOMER_1] and [CUSTOMER_2], then email [CUSTOMER_1]")
                .contains("Done for [CUSTOMER_2]");
        assertThatThrownBy(() -> Redaction.defaults().pattern("customer id", Pattern.compile("x")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A placeholder label is upper-case letters, digits and underscores, such as CUSTOMER_ID, but is \"customer id\"");
    }

    @Test
    void wellKnownKeyShapesAreMaskedWithoutBeingConfigured() {
        String cassette = record(Redaction.defaults(), Recorded.ask(String.join(" | ",
                "openai " + API_KEY,
                "anthropic sk-ant-api03-Zx9Qw7Er5Ty3Ui1Op0As8Df6Gh4Jk2Lz",
                "aws AKIAIOSFODNN7EXAMPLE",
                "google AIzaSyA1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q",
                "groq gsk_Zx9Qw7Er5Ty3Ui1Op0As8Df6Gh4Jk2Lz",
                "github ghp_Zx9Qw7Er5Ty3Ui1Op0As8Df6Gh4Jk2LzAbCd",
                "header Bearer Zx9Qw7Er5Ty3Ui1Op0As8Df6")), "ok");

        assertThat(cassette).contains("openai [SECRET_1] | anthropic [SECRET_2] | aws [SECRET_3] | google [SECRET_4] | groq [SECRET_5] "
                + "| github [SECRET_6] | header [SECRET_7]");
    }

    @Test
    void aKnownSecretThatMaskingCannotReachBlocksTheRecordingAndNothingIsWritten() {
        CassetteStore store = CassetteStore.inMemory();
        store.write(NAME, "the cassette recorded last week");
        ChatCompletionRequest keyAsFieldName = new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "Use the tool")), false, null,
                List.of("{\"type\":\"function\",\"function\":{\"name\":\"call_backoffice\",\"parameters\":{\"" + INTERNAL_TOKEN + "\":{\"type\":\"string\"}}}}"));
        CassetteSession session = recording(store, Redaction.defaults().secrets(INTERNAL_TOKEN));
        session.chat("primary", keyAsFieldName, () -> Recorded.answer("Done"));

        assertThatThrownBy(session::close)
                .isInstanceOf(CassetteSecretException.class)
                .hasMessage("""
                        Cassette "refunds" was not written: it would contain a secret that masking could not remove.
                          line 18: a configured secret value
                        Masking rewrites text values. A secret in a name, such as that of a field, a tool or a model, or in a number stays where it is, so the recording is refused. \
                        Take the secret out of the request, or leave the field out with Redaction.excludeFields(...).""");
        assertThat(store.read(NAME)).contains("the cassette recorded last week");
    }

    @Test
    void aKeyShapedFieldNameOrALongSecretNumberBlocksTheRecordingToo() {
        ChatCompletionRequest keyShapedFieldName = new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "Use the tool")), false, null,
                List.of("{\"type\":\"function\",\"function\":{\"name\":\"t\",\"parameters\":{\"" + API_KEY + "\":{\"type\":\"string\"}}}}"));
        ChatCompletionRequest pinAsSeed = new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "hi")), false, null, List.of(),
                null, null, new GenerationOptions(null, List.of(), null, null, 902104779021L));
        CassetteStore store = CassetteStore.inMemory();

        CassetteSession keyShaped = recording(store, Redaction.defaults());
        keyShaped.chat("primary", keyShapedFieldName, () -> Recorded.answer("Done"));
        CassetteSession pin = recording(store, Redaction.defaults().secrets("902104779021"));
        pin.chat("primary", pinAsSeed, () -> Recorded.answer("Done"));

        assertThatThrownBy(keyShaped::close)
                .isInstanceOf(CassetteSecretException.class)
                .hasMessageContaining("  line 18: text shaped like an API key or token\n")
                .satisfies(refusal -> assertThat(refusal.getMessage()).doesNotContain(API_KEY));
        assertThatThrownBy(pin::close)
                .isInstanceOf(CassetteSecretException.class)
                .hasMessageContaining("a configured secret value");
        assertThat(store.read(NAME)).isEmpty();
    }

    @Test
    void aShortSecretThatIsAlsoANumberStaysWhereItIsOne() {
        ChatCompletionRequest seeded = new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "my pin is 90210477")), false, null, List.of(),
                null, null, new GenerationOptions(null, List.of(), null, null, 90210477L));

        assertThat(record(Redaction.defaults().secrets("90210477"), seeded, "Done")).contains("my pin is [SECRET_1]", "\"seed\": 90210477");
    }

    @Test
    void anExcludedFieldLetsARecordingWithAnUnmaskableSecretThrough() {
        ChatCompletionRequest keyAsFieldName = new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "Use the tool")), false, null,
                List.of("{\"type\":\"function\",\"function\":{\"name\":\"call_backoffice\",\"parameters\":{\"" + INTERNAL_TOKEN + "\":{\"type\":\"string\"}}}}"));

        String cassette = record(Redaction.defaults().secrets(INTERNAL_TOKEN).excludeFields("request.tools"), keyAsFieldName, "Done");

        assertThat(cassette).doesNotContain(INTERNAL_TOKEN).doesNotContain("tools");
    }

    @Test
    void anUnsetSecretIsIgnoredAndAShortOneIsRefused() {
        assertThat(record(Redaction.defaults().secrets(null, "", "  "), Recorded.ask("hello"), "hi")).contains("\"hello\"");
        assertThatThrownBy(() -> Redaction.defaults().secrets("abc"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A secret of 3 characters is too short to mask: it would match ordinary text. Secrets need at least 6 characters.");
    }
}
