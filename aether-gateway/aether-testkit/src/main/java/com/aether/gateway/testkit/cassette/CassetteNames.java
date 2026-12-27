package com.aether.gateway.testkit.cassette;

import java.util.Arrays;
import java.util.regex.Pattern;

final class CassetteNames {

    private static final Pattern FORBIDDEN = Pattern.compile("[\\\\:*?\"<>|\\p{Cntrl}]");

    private CassetteNames() {
    }

    static String requireValid(String name) {
        boolean valid = name != null
                && !name.isEmpty()
                && !FORBIDDEN.matcher(name).find()
                && Arrays.stream(name.split("/", -1)).noneMatch(segment -> segment.isBlank() || segment.equals(".") || segment.equals(".."));
        if (!valid) {
            throw new IllegalArgumentException("Invalid cassette name \"" + name + "\": a name is a relative path such as "
                    + "\"RefundTest/answers\", with segments separated by \"/\", no \".\" or \"..\" segment and none of \\ : * ? \" < > |");
        }
        return name;
    }
}
