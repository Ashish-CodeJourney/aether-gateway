package com.aether.gateway.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import org.junit.jupiter.api.Test;

class EmbeddingModelManifestTest {

    private static final String SHA = "e3dde332c13808c718680e7bf74a574e7e5d06f55bd6e1527e51509dcb8206f3";

    @Test
    void theReleasePinsBothFilesToACommitAndAChecksum() {
        EmbeddingModelManifest manifest = EmbeddingModelManifest.pinned();

        assertThat(manifest.files()).extracting(EmbeddingModelManifest.Entry::name)
                .containsExactlyInAnyOrder("model.onnx", "tokenizer.json");
        assertThat(manifest.files()).allSatisfy(file -> {
            assertThat(file.sha256()).matches("[0-9a-f]{64}");
            assertThat(file.size()).isPositive();
            assertThat(file.source().getScheme()).isEqualTo("https");
            assertThat(file.source().getPath())
                    .as("a commit, never a branch that can move")
                    .containsPattern("/[0-9a-f]{40}/")
                    .doesNotContain("/main/")
                    .doesNotContain("/refs/heads/");
        });
    }

    @Test
    void theReleasePinsTheModelExistingIndexesWereBuiltWith() {
        EmbeddingModelManifest manifest = EmbeddingModelManifest.pinned();

        assertThat(manifest.model().sha256()).isEqualTo(SHA);
        assertThat(manifest.model().size()).isEqualTo(90_387_630L);
        assertThat(manifest.tokenizer().sha256())
                .isEqualTo("da0e79933b9ed51798a3ae27893d3c5fa4a201126cef75586296df9b4d2c62a0");
        assertThat(manifest.tokenizer().size()).isEqualTo(711_661L);
    }

    @Test
    void readsOneFilePerLineAndSkipsCommentsAndBlankLines() {
        EmbeddingModelManifest manifest = EmbeddingModelManifest.parse("""
                # sha256  bytes  name  source

                %s  11  model.onnx      https://example.test/a/model.onnx
                %s  7   tokenizer.json  https://example.test/a/tokenizer.json
                """.formatted(SHA, SHA));

        assertThat(manifest.model())
                .isEqualTo(new EmbeddingModelManifest.Entry("model.onnx", SHA, 11, URI.create("https://example.test/a/model.onnx")));
        assertThat(manifest.tokenizer().size()).isEqualTo(7);
    }

    @Test
    void refusesAManifestThatDoesNotNameBothFiles() {
        assertThatThrownBy(() -> EmbeddingModelManifest.parse(SHA + " 11 model.onnx https://example.test/model.onnx\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tokenizer.json");
    }

    @Test
    void refusesALineThatIsNotAChecksumASizeANameAndASource() {
        assertThatThrownBy(() -> EmbeddingModelManifest.parse("not-a-checksum 11 model.onnx https://example.test/model.onnx\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not-a-checksum");
    }
}
