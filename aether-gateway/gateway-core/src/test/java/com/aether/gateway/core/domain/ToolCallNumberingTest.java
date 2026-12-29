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
        return new ToolCallDelta(index, id, "tool_" + id, "");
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

    private static ToolCallDelta moreUnder(int index, String id) {
        return new ToolCallDelta(index, id, null, "{}");
    }

    @Test
    void anIdThatChangesWithEveryFragmentOfACallDoesNotMakeItSeveral() {
        assertThat(indexesOf(start(0, "r1"), moreUnder(0, "r2"), moreUnder(0, "r3"))).containsExactly(0, 0, 0);
        assertThat(indexesOf(start(0, "r1"), moreUnder(0, "r2"), start(1, "r3"), moreUnder(1, "r4"))).containsExactly(0, 0, 1, 1);
        assertThat(indexesOf(start(0, "r1"), new ToolCallDelta(0, "r2", "", "{}"))).containsExactly(0, 0);
    }

    private static ToolCallDelta named(int index, String id, String name, String arguments) {
        return new ToolCallDelta(index, id, name, arguments);
    }

    @Test
    void aNameThatIsRepeatedWithEveryFragmentUnderAnotherIdDoesNotMakeACallSeveral() {
        assertThat(indexesOf(named(0, "r1", "t", ""), named(0, "r2", "t", "{\"x\":"), named(0, "r3", "t", "1}"))).containsExactly(0, 0, 0);
        assertThat(indexesOf(named(0, "r1", "t", "{\"x\":"), named(0, "r2", "t", "1}"), named(1, "r3", "t", "{"), named(1, "r4", "t", "}")))
                .containsExactly(0, 0, 1, 1);
        assertThat(indexesOf(named(0, "r1", null, ""), named(0, "r2", "t", "{}"))).as("the name comes late").containsExactly(0, 0);
    }

    @Test
    void theSameToolCalledAgainIsAnotherCallOnceTheArgumentsOfTheFirstAreWhole() {
        assertThat(indexesOf(named(0, "a", "t", "{\"x\":1}"), named(0, "b", "t", "{\"x\":2}"))).containsExactly(0, 1);
        assertThat(indexesOf(named(0, "a", "t", "{\"x\""), more(0, ":1}"), named(0, "b", "t", "{\"x\""), more(0, ":2}"), named(0, "c", "t", "{}")))
                .containsExactly(0, 0, 1, 1, 2);
    }

    private static ToolCallDelta more(int index, String arguments) {
        return new ToolCallDelta(index, null, null, arguments);
    }

    @Test
    void anIdThatWasSeenBeforeReturnsToItsOwnCallAlsoWithoutAName() {
        assertThat(indexesOf(start(0, "a"), start(0, "b"), moreUnder(0, "a"), moreUnder(0, "b"))).containsExactly(0, 1, 0, 1);
        assertThat(indexesOf(start(0, "a"), moreUnder(0, "a2"), start(0, "b"), moreUnder(0, "a2"), more(0))).containsExactly(0, 0, 1, 0, 0);
    }

    @Test
    void theOtherWaysProvidersNumberTheirCallsAreUnderstood() {
        assertThat(indexesOf(start(0, "a"), moreUnder(0, ""), more(0))).as("the id is empty after the first fragment").containsExactly(0, 0, 0);
        assertThat(indexesOf(start(0, null), moreUnder(0, "a"), more(0))).as("the id comes late").containsExactly(0, 0, 0);
        assertThat(indexesOf(start(0, "a"), start(1, "a"), more(0), more(1))).as("one id at two indexes").containsExactly(0, 1, 0, 1);
    }

    @Test
    void theRestOfTheFragmentIsUntouched() {
        ToolCallNumbering numbering = new ToolCallNumbering();
        numbering.numbered(start(0, "a"));

        assertThat(numbering.numbered(new ToolCallDelta(0, "b", "list", "{\"page\":1}"))).isEqualTo(new ToolCallDelta(1, "b", "list", "{\"page\":1}"));
    }
}
