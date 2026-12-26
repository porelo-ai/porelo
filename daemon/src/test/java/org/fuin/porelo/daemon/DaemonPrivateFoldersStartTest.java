package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Starts the program in a process of its own, in a home whose default access list opens everything
 * new to all. Harm: what the program writes there later is readable by everybody.
 */
class DaemonPrivateFoldersStartTest {

    @TempDir Path dir;

    @Test
    void theStartLeavesItsOwnFoldersWithoutAListAndTheHomeWithIts() throws Exception {
        final Path home = Files.createDirectory(dir.resolve("home"));
        run(new ProcessBuilder("setfacl", "-d", "-m", "u::rwx,g::rwx,o::rwx", home.toString()));

        final ProcessBuilder start =
                new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "--enable-native-access=ALL-UNNAMED",
                        "-cp",
                        System.getProperty("java.class.path"),
                        PoreloDaemon.class.getName(),
                        "--version");
        start.environment().keySet().removeIf(name -> name.startsWith("XDG_"));
        start.environment().put("HOME", home.toString());
        run(start);

        for (final String own :
                List.of(
                        ".config/porelo",
                        ".local/share/porelo",
                        ".local/state/porelo",
                        "porelo/reviews")) {
            final Path written = Files.createDirectory(home.resolve(own).resolve("made-later"));
            assertThat(
                            PosixFilePermissions.toString(
                                    Files.getPosixFilePermissions(home.resolve(own))))
                    .as(own)
                    .isEqualTo("rwx------");
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(written)))
                    .as("a folder made in %s is not opened to all", own)
                    .isNotEqualTo("rwxrwxrwx");
        }
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(
                                        Files.createDirectory(home.resolve("beside")))))
                .as("the home's own list still holds")
                .isEqualTo("rwxrwxrwx");
    }

    private void run(final ProcessBuilder command) throws Exception {
        final Path said = dir.resolve("said");
        final Process process =
                command.redirectErrorStream(true).redirectOutput(said.toFile()).start();
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("ended in time").isTrue();
        assertThat(process.exitValue()).as("%s", Files.readString(said)).isZero();
    }
}
