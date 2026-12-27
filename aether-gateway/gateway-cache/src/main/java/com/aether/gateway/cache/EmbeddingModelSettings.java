package com.aether.gateway.cache;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

/**
 * How the gateway gets its embedding model and what it does without it.
 *
 * @param enabled false turns the semantic cache off: the model is neither loaded nor downloaded
 * @param required true makes a model that cannot be loaded stop the start
 * @param modelDirectory a directory already holding the files; with it set nothing is downloaded
 * @param mirror where to download the files from instead of their pinned sources (checksums still apply)
 * @param downloadDirectory where downloaded files are kept between starts
 * @param retryBackoff the wait before the first background retry; it doubles up to ten minutes
 */
public record EmbeddingModelSettings(
        boolean enabled,
        boolean required,
        Optional<Path> modelDirectory,
        Optional<URI> mirror,
        Path downloadDirectory,
        Duration retryBackoff) {

    public EmbeddingModelFiles.Source source() {
        return modelDirectory
                .<EmbeddingModelFiles.Source>map(EmbeddingModelFiles.LocalDirectory::new)
                .orElseGet(() -> new EmbeddingModelFiles.Download(
                        downloadDirectory, mirror, RetryingModelResource.RetryPolicy.DEFAULT));
    }
}
