package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Keeps the machine list out of the wire module and the name of the module that holds it out of
 * everything else: the list lives in a neutral module of its own, and Porelo does not know it.
 */
class WireHoldsNoHostListTest {

    /** What the removed list was called, split so that this file does not name it. */
    private static final List<String> NAMES =
            List.of("Machine" + "List", "machines" + "-1", "front" + "end.json");

    private static final String MODULE = "porelo-" + "connections";

    private static boolean released(final String path) {
        return path.equals("CHANGELOG.md") || path.startsWith("changelog/v");
    }

    /** The files that hold what must be absent: a file of the wire module, or any text. */
    static List<String> offenders(final Path root, final List<Path> files) throws IOException {
        final List<String> found = new ArrayList<>();
        for (final Path file : files) {
            final String path = root.relativize(file).toString().replace('\\', '/');
            if (released(path) || path.endsWith("WireHoldsNoHostListTest.java")) {
                continue;
            }
            for (final String name : NAMES) {
                if (path.contains(name)) {
                    found.add(path + " is named " + name);
                }
            }
            final String text = Files.readString(file, StandardCharsets.ISO_8859_1);
            for (final String name : NAMES) {
                if (text.contains(name)) {
                    found.add(path + " holds " + name);
                }
            }
            if (text.contains(MODULE)) {
                found.add(path + " names " + MODULE);
            }
        }
        return found;
    }

    // Harm: the list of machines comes back into the wire module, or Porelo starts to know the
    // module that holds it, and every client's list moves with a Porelo release again.
    @Test
    void theWireModuleHoldsNoHostListAndNothingNamesTheModuleThatHoldsIt() throws IOException {
        final Path root = RepositoryFiles.root();

        assertThat(offenders(root, RepositoryFiles.of(root))).isEmpty();
    }

    // The scan is shown to fail on what it looks for.
    @Test
    void aPlantedHostListOrAModuleNameIsFound(@TempDir final Path dir) throws IOException {
        Files.createDirectories(dir.resolve("wire/src/main/java"));
        Files.writeString(
                dir.resolve("wire/src/main/java/Machine" + "List.java"),
                "class Machine" + "List {}");
        Files.writeString(dir.resolve("doc.md"), "see " + MODULE + "\n");
        Files.writeString(dir.resolve("CHANGELOG.md"), MODULE + "\n");

        assertThat(offenders(dir, RepositoryFiles.of(dir)))
                .hasSize(3)
                .anyMatch(each -> each.startsWith("wire/src/main/java/Machine"))
                .anyMatch(each -> each.equals("doc.md names " + MODULE));
    }
}
