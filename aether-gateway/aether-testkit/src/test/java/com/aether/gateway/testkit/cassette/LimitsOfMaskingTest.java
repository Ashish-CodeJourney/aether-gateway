package com.aether.gateway.testkit.cassette;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** What masking does not find is said once, in the same words in the guide and in the Javadoc. */
class LimitsOfMaskingTest {

    private static final Path GUIDE = Path.of("../../docs/guides/testkit.md");
    private static final Path SOURCE = Path.of("src/main/java/com/aether/gateway/testkit/cassette/Redaction.java");

    private static List<String> inTheGuide() throws IOException {
        String guide = Files.readString(GUIDE);
        String list = guide.substring(guide.indexOf("#### What masking does not find"));
        return Pattern.compile("(?m)^- (.*)$").matcher(list.substring(0, list.indexOf("\n#", 1))).results().map(item -> item.group(1)).toList();
    }

    private static List<String> inTheJavadoc() throws IOException {
        String source = Files.readString(SOURCE);
        String list = source.substring(source.indexOf("What masking does not find"));
        return Pattern.compile("(?s)<li>(.*?)</li>").matcher(list.substring(0, list.indexOf("</ul>"))).results()
                .map(item -> item.group(1).replaceAll("\\s*\\n \\*\\s*", " ").strip()).toList();
    }

    @Test
    void theGuideAndTheJavadocSayTheSame() throws IOException {
        assertThat(inTheGuide()).hasSizeGreaterThan(4).isEqualTo(inTheJavadoc());
    }
}
