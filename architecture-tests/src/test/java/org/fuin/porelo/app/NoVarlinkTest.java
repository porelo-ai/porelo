package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Finds a class or resource of varlink in what the modules pack into their jars. Harm: a second
 * description of a contract ships beside the generated one, and the two come to disagree.
 */
class NoVarlinkTest {

    private static final Path CLASSES = Path.of("target", "classes");

    @Test
    void noModulePacksAVarlinkClassOrResource() throws IOException {
        final List<String> packed = packed(RepositoryFiles.root());

        assertThat(packed)
                .as("what the modules pack is read")
                .anyMatch(file -> file.endsWith("org/fuin/porelo/daemon/PoreloDaemon.class"));
        assertThat(packed).filteredOn(NoVarlinkTest::varlink).isEmpty();
    }

    @Test
    void aPlantedClassAndAPlantedContractAreFound(@TempDir final Path root) throws IOException {
        final Path classes = root.resolve("some/module").resolve(CLASSES);
        for (final String planted :
                List.of(
                        "org/example/VarlinkServer.class",
                        "org.example.Some1.varlink",
                        "Kept.class")) {
            Files.createDirectories(classes.resolve(planted).getParent());
            Files.createFile(classes.resolve(planted));
        }

        assertThat(packed(root))
                .filteredOn(NoVarlinkTest::varlink)
                .containsExactlyInAnyOrder(
                        "some/module/target/classes/org/example/VarlinkServer.class",
                        "some/module/target/classes/org.example.Some1.varlink");
    }

    private static boolean varlink(final String file) {
        return file.toLowerCase(Locale.ROOT).contains("varlink");
    }

    /** Every file below a module's packed folder, relative to the root. */
    private static List<String> packed(final Path root) throws IOException {
        final List<String> packed = new ArrayList<>();
        Files.walkFileTree(
                root,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(
                            final Path folder, final BasicFileAttributes attributes) {
                        final String name = String.valueOf(folder.getFileName());
                        // A module's sources and the repository's own folders hold no packed file.
                        return !folder.equals(root) && (name.startsWith(".") || name.equals("src"))
                                ? FileVisitResult.SKIP_SUBTREE
                                : FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(
                            final Path file, final BasicFileAttributes attributes) {
                        final Path within = root.relativize(file);
                        if (within.toString().contains(CLASSES.toString())) {
                            packed.add(within.toString());
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
        return packed;
    }
}
