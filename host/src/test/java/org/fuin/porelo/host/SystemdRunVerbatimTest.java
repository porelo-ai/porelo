package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Every program the host tool starts through systemd-run gets its arguments as they are given.
 *
 * <p>Since systemd 254 the service manager replaces {@code $NAME} and {@code $$} in a transient
 * unit's command unless it is told not to, so a class that runs systemd-run without the option
 * hands a branch name, a path or a route holding {@code $} on changed.
 */
class SystemdRunVerbatimTest {

    private static final Path MAIN = Path.of("src", "main", "java");

    /**
     * The option; the text of {@code Scope.VERBATIM} in core-process, kept apart from this copy.
     */
    private static final String OPTION = "--expand-environment=no";

    @Test
    void theOptionIsTheOneCoreUses() {
        assertThat(HostPrograms.SYSTEMD_RUN_VERBATIM).isEqualTo(OPTION);
    }

    @Test
    void everyClassThatRunsSystemdRunNamesTheOption() throws IOException {
        final List<Path> running;
        try (Stream<Path> files = Files.walk(MAIN)) {
            running =
                    files.filter(file -> file.toString().endsWith(".java"))
                            .filter(this::runs)
                            .toList();
        }
        assertThat(running)
                .as("the classes that run systemd-run, found under %s", MAIN.toAbsolutePath())
                .hasSizeGreaterThanOrEqualTo(4);
        for (final Path file : running) {
            assertThat(read(file))
                    .as("%s runs systemd-run and must hand its arguments on unexpanded", file)
                    .contains("SYSTEMD_RUN_VERBATIM");
        }
    }

    /** Whether a line names the program as a string, other than to require that it is installed. */
    private boolean runs(final Path file) {
        return read(file)
                .lines()
                .anyMatch(line -> line.contains("\"systemd-run\"") && !line.contains("require("));
    }

    private static String read(final Path file) {
        try {
            return Files.readString(file);
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
