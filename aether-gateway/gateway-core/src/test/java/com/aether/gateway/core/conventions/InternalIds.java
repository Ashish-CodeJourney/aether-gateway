package com.aether.gateway.core.conventions;

import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/**
 * The ids this project uses for its own planning: requirement ids
 * ("F9.3"), milestones ("M9"), acceptance criteria ("AC4"), decision
 * records ("ADR-032"), the requirements document ("PRD"), plan phases
 * ("Phase 08") and issue numbers ("Issue #166", "#166"). They mean
 * nothing to someone who only has the product in front of them.
 */
final class InternalIds {

    private static final Pattern ID = Pattern.compile(
            "\\bF\\d{1,2}(?:\\.\\d{1,2})*\\b"
                    + "|\\bM\\d{1,2}\\b"
                    + "|\\bAC\\d{1,2}\\b"
                    + "|\\bADR-\\d+\\b"
                    + "|\\bPRD\\b"
                    + "|\\bPhase \\d+\\b"
                    + "|\\b[Ii]ssue #\\d+"
                    + "|(?<![\\w&#/])#\\d{2,5}\\b");

    private InternalIds() {
    }

    static List<String> in(String text) {
        return ID.matcher(text).results().map(MatchResult::group).toList();
    }
}
