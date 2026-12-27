package com.aether.gateway.core.conventions;

import com.aether.gateway.core.conventions.ProductionSources.Text;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * What a user reads at runtime (exception messages, HTTP error bodies,
 * log lines, CLI output, startup failures) is written as string literals
 * in production code. None of them may name an internal id, and a link
 * to the documentation in one of them must lead somewhere.
 *
 * <p>Comments are not looked at: an id there is for the maintainer.
 */
class UserFacingTextTest {

    private static final Path DOCS = Path.of("..", "..", "docs");
    private static final String DOCS_SITE = "https://ashish-codejourney.github.io/aether-gateway/docs/";
    private static final Pattern DOCS_LINK = Pattern.compile(Pattern.quote(DOCS_SITE) + "[\\w./#%-]*");
    private static final Pattern HEADING = Pattern.compile("(?m)^#{1,6}\\s+(.+?)\\s*$");

    private record DocsLink(Text foundIn, String url) {

        private String target() {
            return url.substring(DOCS_SITE.length());
        }

        String page() {
            return target().replaceAll("#.*$", "").replaceAll("/$", "");
        }

        String anchor() {
            return target().contains("#") ? target().substring(target().indexOf('#') + 1) : "";
        }
    }

    private static List<Text> stringLiterals() {
        return ProductionSources.javaFiles().stream()
                .flatMap(file -> ProductionSources.stringLiteralsOf(file).stream())
                .toList();
    }

    private static List<DocsLink> docsLinksIn(List<Text> texts) {
        return texts.stream()
                .flatMap(text -> DOCS_LINK.matcher(text.text()).results().map(MatchResult::group).map(url -> new DocsLink(text, url)))
                .toList();
    }

    private static List<Path> pageFilesFor(DocsLink link) {
        return List.of(DOCS.resolve(link.page() + ".md"), DOCS.resolve(link.page()).resolve("index.md"));
    }

    private static boolean leadsSomewhere(DocsLink link) {
        return pageFilesFor(link).stream()
                .filter(Files::isRegularFile)
                .anyMatch(page -> link.anchor().isEmpty() || headingAnchorsOf(page).contains(link.anchor()));
    }

    private static List<String> headingAnchorsOf(Path page) {
        try {
            return HEADING.matcher(Files.readString(page)).results().map(heading -> anchorOf(heading.group(1))).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The anchor the documentation site gives a heading: lower case, punctuation dropped, spaces to hyphens. */
    static String anchorOf(String heading) {
        return heading.toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}\\s_-]", "")
                .replaceAll("\\s", "-");
    }

    @Test
    void noStringLiteralInProductionCodeNamesAnInternalId() {
        List<Text> literals = stringLiterals();

        assertThat(literals).hasSizeGreaterThan(5_000);
        assertThat(literals.stream().filter(literal -> !InternalIds.in(literal.text()).isEmpty()))
                .as("string literals that name an internal id; say what the user should do in plain words instead")
                .isEmpty();
    }

    @Test
    void everyLinkToTheDocumentationInAStringLiteralLeadsToAPageAndHeadingThatExist() {
        List<DocsLink> links = docsLinksIn(stringLiterals());

        assertThat(links).as("the self-hosted provider message links to its guide").isNotEmpty();
        assertThat(links.stream().filter(link -> !leadsSomewhere(link)))
                .as("documentation links in messages with no page or heading behind them")
                .isEmpty();
    }

    @Test
    void theIdCheckRecognisesTheProjectsPlanningIdsAndLeavesOrdinaryTextAlone() {
        assertThat(InternalIds.in("rejected per F9.3")).containsExactly("F9.3");
        assertThat(InternalIds.in("see F3 and F3.2, milestone M9, AC4")).containsExactly("F3", "F3.2", "M9", "AC4");
        assertThat(InternalIds.in("Issue #166, ADR-032, PRD section 10, Phase 08 and (#59)"))
                .containsExactly("Issue #166", "ADR-032", "PRD", "Phase 08", "#59");
        assertThat(InternalIds.in("HTTP 503 from gpt-4o on route m1; SHA-256 0xF3F3; item #1; color &#39; /issues/#123; MAX_F1 FM9")).isEmpty();
    }

    @Test
    void theScanReadsStringLiteralsAndTextBlocksAndSkipsCommentsAndCharacters() {
        String source = """
                // "not this", per F9.3
                /** "nor this" */
                class Sample {
                    /* "nor this" */
                    String message = "this one" + '"' + "and \\"this\\" one"; // "not this"
                    String block = \"\"\"
                            a text
                            block\"\"\";
                }
                """;

        assertThat(ProductionSources.stringLiterals(Path.of("Sample.java"), source))
                .extracting(Text::line, text -> text.text().strip().replaceAll("\\s+", " "))
                .containsExactly(
                        tuple(5, "this one"),
                        tuple(5, "and \\\"this\\\" one"),
                        tuple(6, "a text block"));
        assertThat(ProductionSources.javadoc(Path.of("Sample.java"), source))
                .extracting(Text::line, Text::text)
                .containsExactly(tuple(2, "/** \"nor this\" */"));
    }

    @Test
    void anAnchorIsTheHeadingInLowerCaseWithoutPunctuationAndWithHyphensForSpaces() {
        assertThat(anchorOf("Self-hosted models (Ollama, vLLM and others)")).isEqualTo("self-hosted-models-ollama-vllm-and-others");
        assertThat(anchorOf("What it adds to your classpath")).isEqualTo("what-it-adds-to-your-classpath");
    }
}
