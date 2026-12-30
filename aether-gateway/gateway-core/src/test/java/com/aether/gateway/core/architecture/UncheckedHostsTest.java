package com.aether.gateway.core.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Loading a routing file without resolving its hosts switches off the
 * check that a host name does not lead to a private address. Only a
 * test library may do that, so its one caller is pinned here.
 */
class UncheckedHostsTest {

    private static final Path MODULES = Path.of("..");

    @Test
    void onlyTheTestKitForSpringLoadsRoutesWithoutResolvingTheirHosts() throws IOException {
        assertThat(callersOf("withoutResolvingHosts()")).containsExactly("aether-testkit-spring/TestRouting.java");
    }

    private static List<String> callersOf(String method) throws IOException {
        try (Stream<Path> modules = Files.list(MODULES)) {
            return modules.map(module -> module.resolve("src/main/java")).filter(Files::isDirectory)
                    .flatMap(sources -> filesCalling(method, sources).map(file -> sources.getName(sources.getNameCount() - 4) + "/" + file.getFileName()))
                    .sorted().toList();
        }
    }

    private static Stream<Path> filesCalling(String method, Path sources) {
        try (Stream<Path> files = Files.walk(sources)) {
            return files.filter(file -> file.toString().endsWith(".java"))
                    .filter(file -> read(file).contains("." + method) || read(file).contains("::" + method.replace("()", "")))
                    .toList().stream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
