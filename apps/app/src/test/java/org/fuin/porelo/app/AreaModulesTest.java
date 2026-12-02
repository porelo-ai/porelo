package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for the area modules the command line is built from: what each must carry for the native
 * binary.
 */
class AreaModulesTest {

    @Test
    void everyAreaWithCommandsCarriesTheirReflectionMetadata() throws IOException {

        // Without its metadata a module builds and passes every test on the JVM, and only the
        // native binary fails - at the first command of that area anybody runs.
        final Path root = Path.of("").toAbsolutePath().getParent();
        assertThat(withCommands(root))
                .as("area modules with commands under %s", root)
                .hasSizeGreaterThan(5);
        assertThat(missingMetadata(root)).isEmpty();
    }

    @Test
    void aModuleWithCommandsAndNoMetadataIsFound(@TempDir Path root) throws IOException {
        final Path source = root.resolve("app-x/src/main/java/org/fuin/porelo/app/XCommand.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "@Command(name = \"x\") class XCommand {}");

        assertThat(missingMetadata(root))
                .containsExactly(
                        "app-x: no reachability-metadata.json", "app-x: no native test of its own");
    }

    @Test
    void aModuleThatLetsPicocliGenerateItsMetadataIsFound(@TempDir Path root) throws IOException {
        final Path source = root.resolve("app-x/src/main/java/org/fuin/porelo/app/XCommand.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "@Command(name = \"x\") class XCommand {}");
        final Path metadata =
                root.resolve(
                        "app-x/src/main/resources/META-INF/native-image/org.fuin.porelo/porelo-app-x/reachability-metadata.json");
        Files.createDirectories(metadata.getParent());
        Files.writeString(metadata, "{}");
        Files.writeString(
                root.resolve("app-x/pom.xml"),
                "<porelo.native.test.skip>false</porelo.native.test.skip>"
                        + "<artifactId>picocli-codegen</artifactId>"
                        + "<arg>-Adisable.reflect.config</arg>");

        assertThat(missingMetadata(root))
                .containsExactly("app-x: picocli's processor generates metadata beside it");
    }

    private static List<String> withCommands(Path root) throws IOException {
        final List<String> modules = new ArrayList<>();
        try (Stream<Path> all = Files.list(root)) {
            for (final Path module :
                    all.filter(each -> each.getFileName().toString().matches("app(-[a-z]+)?"))
                            .sorted()
                            .toList()) {
                final Path sources = module.resolve("src/main/java");
                if (!Files.isDirectory(sources)) {
                    continue;
                }
                try (Stream<Path> files = Files.walk(sources)) {
                    if (files.filter(file -> file.toString().endsWith(".java"))
                            .anyMatch(AreaModulesTest::command)) {
                        modules.add(module.getFileName().toString());
                    }
                }
            }
        }
        return modules;
    }

    private static List<String> missingMetadata(Path root) throws IOException {
        final List<String> missing = new ArrayList<>();
        for (final String module : withCommands(root)) {
            // Each module ships its own commands' metadata and proves it with its native test;
            // picocli's processor only checks, since what it generates follows subcommands into
            // other modules and would cover a gap in the shipped file.
            final Path shipped =
                    root.resolve(module)
                            .resolve(
                                    "src/main/resources/META-INF/native-image/org.fuin.porelo/porelo-"
                                            + module
                                            + "/reachability-metadata.json");
            if (!Files.isRegularFile(shipped)) {
                missing.add(module + ": no reachability-metadata.json");
            }
            final Path pom = root.resolve(module).resolve("pom.xml");
            final String build = Files.isRegularFile(pom) ? Files.readString(pom) : "";
            if (!build.contains("<porelo.native.test.skip>false</porelo.native.test.skip>")) {
                missing.add(module + ": no native test of its own");
            }
            if (build.contains("<artifactId>picocli-codegen</artifactId>")
                    && !(build.contains("<arg>-Adisable.reflect.config</arg>")
                            && build.contains("<arg>-Adisable.proxy.config</arg>")
                            && build.contains("<arg>-Adisable.resource.config</arg>"))) {
                missing.add(module + ": picocli's processor generates metadata beside it");
            }
        }
        return missing;
    }

    private static boolean command(Path file) {
        try {
            return Files.readString(file).contains("@Command(");
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }
}
