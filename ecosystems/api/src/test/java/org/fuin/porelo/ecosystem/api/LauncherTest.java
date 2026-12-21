package org.fuin.porelo.ecosystem.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A launcher starts its main class from a folder whose name holds a quote, values intact. */
class LauncherTest {

    private static final String VARIABLE = "PORELO_LAUNCHER_VALUE";

    @TempDir Path directory;

    @Test
    void aQuoteInTheClassPathAndTheValuesReachesTheMainClassUnchanged() throws Exception {
        final Path folder = Files.createDirectories(directory.resolve("it's here"));
        final Path executable =
                Launcher.write(
                        folder.resolve("adapter"),
                        Map.of(VARIABLE, "a 'quoted' value; echo marker"),
                        classes(folder.resolve("classes'")).toString(),
                        Echo.class.getName(),
                        "it's",
                        "'echo marker'");

        assertThat(started(executable, "first"))
                .containsExactly("a 'quoted' value; echo marker", "first", "it's", "'echo marker'");
    }

    @Test
    void whatTheShellExpandsReachesTheMainClassUnchanged() throws Exception {
        final String value = "-$HOME `echo marker` back\\slash\nnext line";
        final Path folder = Files.createDirectories(directory.resolve("$HOME `echo marker` \\"));
        final Path executable =
                Launcher.write(
                        folder.resolve("adapter"),
                        Map.of(VARIABLE, value),
                        classes(folder.resolve("classes")).toString(),
                        Echo.class.getName(),
                        value);

        assertThat(started(executable, "first")).containsExactly(value, "first", value);
    }

    /** Starts a launcher and returns what its main class printed, value by value. */
    private static List<String> started(final Path executable, final String argument)
            throws IOException, InterruptedException {
        final Process process =
                new ProcessBuilder(executable.toString(), argument)
                        .redirectErrorStream(true)
                        .start();
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).as("the launcher ends").isTrue();
        final String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.exitValue()).as(output).isZero();
        return List.of(output.split("\0"));
    }

    /** A class path holding only the echoing main class, in a folder of the given name. */
    private static Path classes(final Path root) throws IOException {
        final String name = Echo.class.getName().replace('.', '/') + ".class";
        final Path file = root.resolve(name);
        Files.createDirectories(file.getParent());
        try (InputStream in =
                Objects.requireNonNull(ClassLoader.getSystemResourceAsStream(name), name)) {
            Files.copy(in, file);
        }
        return root;
    }

    /**
     * Prints the variable it is given and then each argument, each ended by a NUL, which no value
     * holds, so a line break in a value stays part of it.
     */
    public static final class Echo {
        /**
         * Prints the variable and the arguments.
         *
         * @param args The arguments.
         */
        public static void main(final String[] args) {
            System.out.print(System.getenv(VARIABLE) + "\0");
            List.of(args).forEach(argument -> System.out.print(argument + "\0"));
            System.out.flush();
        }
    }
}
