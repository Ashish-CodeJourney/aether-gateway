package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Fragments of one tool call share an index and no two calls do, also when a provider numbers its calls badly or not at all. */
class ToolCallNumberingTest {

    private static List<Integer> indexesOf(ToolCallDelta... deltas) {
        ToolCallNumbering numbering = new ToolCallNumbering();
        return Stream.of(deltas).map(numbering::numbered).map(ToolCallDelta::index).toList();
    }

    private static ToolCallDelta start(int index, String id) {
        return new ToolCallDelta(index, id, "a_tool", "");
    }

    private static ToolCallDelta more(int index) {
        return new ToolCallDelta(index, null, null, "{}");
    }

    @Test
    void callsThatAreNumberedWellKeepTheirNumbers() {
        assertThat(indexesOf(start(0, "a"), more(0), start(1, "b"), more(0), more(1))).containsExactly(0, 0, 1, 0, 1);
        assertThat(indexesOf(start(1, "b"), start(0, "a"), more(1), more(0))).containsExactly(1, 0, 1, 0);
    }

    @Test
    void anotherIdAtTheSameIndexIsAnotherCall() {
        assertThat(indexesOf(start(0, "a"), more(0), start(0, "b"), more(0), start(0, "c"))).containsExactly(0, 0, 1, 1, 2);
    }

    @Test
    void aNewCallNeverTakesTheNumberOfAnother() {
        assertThat(indexesOf(start(0, "a"), start(1, "b"), start(0, "c"), more(1), more(0))).containsExactly(0, 1, 2, 1, 2);
        assertThat(indexesOf(start(0, "a"), start(0, "b"), start(1, "c"), more(1), more(0))).containsExactly(0, 1, 2, 2, 1);
    }

    @Test
    void anIdThatIsRepeatedWithEveryFragmentIsStillOneCall() {
        assertThat(indexesOf(start(0, "a"), start(0, "a"), start(0, "b"), start(0, "a"), start(0, ""))).containsExactly(0, 0, 1, 0, 0);
    }

    @Test
    void theRestOfTheFragmentIsUntouched() {
        ToolCallNumbering numbering = new ToolCallNumbering();
        numbering.numbered(start(0, "a"));

        assertThat(numbering.numbered(new ToolCallDelta(0, "b", "list", "{\"page\":1}"))).isEqualTo(new ToolCallDelta(1, "b", "list", "{\"page\":1}"));
    }
}
