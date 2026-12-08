package com.aether.gateway.starter;

import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class ResourcePaths {

    private ResourcePaths() {
    }

    static Path resolve(ResourceLoader loader, String location) {
        Resource resource = loader.getResource(location);
        if (!resource.exists()) {
            throw new IllegalStateException("Aether configuration not found at " + location);
        }
        try {
            return resource.isFile() ? resource.getFile().toPath() : copyToTempFile(resource);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read Aether configuration at " + location, e);
        }
    }

    private static Path copyToTempFile(Resource resource) throws IOException {
        Path target = Files.createTempFile("aether-", ".yaml");
        target.toFile().deleteOnExit();
        try (InputStream in = resource.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }
}
