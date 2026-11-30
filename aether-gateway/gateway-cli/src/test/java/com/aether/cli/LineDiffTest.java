package com.aether.cli;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LineDiffTest {

    @Test
    void marksRemovedAddedAndUnchangedLinesInOrder() {
        assertThat(LineDiff.diff(List.of("a", "b", "c"), List.of("a", "x", "c", "d")))
                .containsExactly(" a", "-b", "+x", " c", "+d");
    }

    @Test
    void anEmptyBeforeIsAllAdditions() {
        assertThat(LineDiff.diff(List.of(), List.of("a", "b"))).containsExactly("+a", "+b");
    }

    @Test
    void identicalInputsHaveOnlyContext() {
        assertThat(LineDiff.diff(List.of("a", "b"), List.of("a", "b"))).containsExactly(" a", " b");
    }

    @Test
    void prefersKeepingTheLongestCommonSubsequence() {
        assertThat(LineDiff.diff(List.of("x", "a", "b"), List.of("a", "b", "y")))
                .containsExactly("-x", " a", " b", "+y");
    }
}
