package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Holds a faulty setup script to the folder of its test. */
class ScriptEnvironmentTest {

    @TempDir private Path dir;

    private Path folder;

    private Path outside;

    private ScriptEnvironment environment;

    @BeforeEach
    void setUp() throws IOException {
        folder = Files.createDirectory(dir.resolve("own"));
        outside = Files.writeString(dir.resolve("outside"), "kept");
        environment = new ScriptEnvironment(folder);
    }

    @Test
    void nothingOfTheCallersEnvironmentIsThere() throws Exception {
        assertThat(ran("env").lines().map(line -> line.replaceAll("=.*", "")))
                .contains("HOME", "PATH")
                .isSubsetOf("HOME", "LC_ALL", "PATH", "PWD", "TMPDIR", "OLDPWD", "SHLVL", "_");
        assertThat(ran("echo \"$HOME\"")).startsWith(folder.toString());
    }

    @Test
    void whatLiesOutsideIsNeitherRemovedNorReplaced() throws Exception {
        final Path own = Files.writeString(folder.resolve("a"), "own");

        ran("rm '" + outside + "'; mv a b; cp '" + own + "' '" + outside + "'");
        ran("rm '" + folder + "/../outside'");

        assertThat(outside).hasContent("kept");
        assertThat(own).exists();
        assertThatThrownBy(environment::requireNothingRefused)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("rm " + outside);
    }

    @Test
    void whatLiesInsideIsRemoved() throws Exception {
        final Path own = Files.writeString(folder.resolve("a"), "own");

        ran("rm '" + own + "'");

        assertThat(own).doesNotExist();
        environment.requireNothingRefused();
    }

    @Test
    void noProgramOfTheMachineThatChangesItIsFound() throws Exception {
        for (final String name :
                List.of("apt-get", "dnf", "loginctl", "rpm", "sudo", "systemctl", "userdel")) {
            assertThat(ran("command -v " + name)).as(name).isEmpty();
        }
    }

    private String ran(final String line) throws IOException, InterruptedException {
        final ProcessBuilder builder =
                new ProcessBuilder("/bin/sh", "-c", line)
                        .redirectError(ProcessBuilder.Redirect.DISCARD);
        environment.give(builder, Files.createDirectories(folder.resolve("bin")));
        final Process process = builder.start();
        final String out = new String(process.getInputStream().readAllBytes());
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the line ended").isTrue();
        return out;
    }
}
