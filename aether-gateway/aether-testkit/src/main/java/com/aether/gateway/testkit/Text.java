package com.aether.gateway.testkit;

final class Text {

    private Text() {
    }

    static String quoted(String text, int maxLength) {
        String shown = text.length() <= maxLength ? text : text.substring(0, maxLength) + "...";
        return "\"" + shown + "\"";
    }
}
