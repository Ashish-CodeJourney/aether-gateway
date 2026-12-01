package com.aether.gateway.core.domain.pii;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class StreamingRestorerTest {

    private static final PiiVault VAULT = new PiiVault(Map.of("[EMAIL_1]", "a@b.io", "[IP_ADDRESS_2]", "10.0.0.1"));

    private static List<String> feed(PiiVault vault, String... deltas) {
        List<String> emitted = new ArrayList<>();
        StreamingRestorer restorer = StreamingRestorer.of(vault);
        for (String delta : deltas) {
            StreamingRestorer.Step step = restorer.accept(delta);
            emitted.add(step.emitted());
            restorer = step.next();
        }
        emitted.add(restorer.flush());
        return emitted;
    }

    @Test
    void restoresAPlaceholderContainedInOneChunk() {
        assertThat(feed(VAULT, "hi [EMAIL_1] bye")).containsExactly("hi a@b.io bye", "");
    }

    @Test
    void holdsBackAPlaceholderSplitAcrossChunksUntilItCompletes() {
        assertThat(feed(VAULT, "mail [EM", "AIL", "_1] now")).containsExactly("mail ", "", "a@b.io now", "");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 5, 7, 11})
    void reassemblesTheSameTextWhateverTheChunkBoundaries(int size) {
        String text = "Reply to [EMAIL_1] from [IP_ADDRESS_2] or [UNKNOWN_9] [x] end[";
        List<String> chunks = new ArrayList<>();
        for (int i = 0; i < text.length(); i += size) {
            chunks.add(text.substring(i, Math.min(text.length(), i + size)));
        }

        String joined = String.join("", feed(VAULT, chunks.toArray(String[]::new)));

        assertThat(joined).isEqualTo("Reply to a@b.io from 10.0.0.1 or [UNKNOWN_9] [x] end[");
    }

    @Test
    void releasesABracketAsSoonAsItCannotBeAPlaceholder() {
        assertThat(feed(VAULT, "array[", "0] done")).containsExactly("array", "[0] done", "");
    }

    @Test
    void releasesAnOverlongBracketRunInsteadOfBufferingForever() {
        String longRun = "[" + "A".repeat(80);

        List<String> emitted = feed(VAULT, longRun);

        assertThat(emitted.getFirst()).isEqualTo(longRun);
    }

    @Test
    void flushesAnUnterminatedTailAtTheEndOfTheStream() {
        assertThat(feed(VAULT, "trailing [EMAIL_")).containsExactly("trailing ", "[EMAIL_");
    }

    @Test
    void passesTextStraightThroughWithAnEmptyVault() {
        assertThat(feed(PiiVault.EMPTY, "x [EM", "AIL_1]")).containsExactly("x [EM", "AIL_1]", "");
    }
}
