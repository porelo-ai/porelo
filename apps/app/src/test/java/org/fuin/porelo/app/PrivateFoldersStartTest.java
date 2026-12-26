package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.core.config.XdgPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Starts the program in a process of its own, in a home whose default access list opens everything
 * new to all. Harm: what the program writes there later is readable by everybody.
 */
class PrivateFoldersStartTest {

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
                        PoreloCli.class.getName(),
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

    @Test
    void whatTheProcessWritesAfterItsStartIsTheOwnersAloneWhateverItsUmaskWas() throws Exception {
        final Path home = Files.createDirectory(dir.resolve("home"));
        run(new ProcessBuilder("setfacl", "-d", "-m", "u::rwx,g::rwx,o::rwx", home.toString()));

        final ProcessBuilder start =
                new ProcessBuilder(
                        "sh",
                        "-c",
                        "umask 000 && exec \"$@\"",
                        "sh",
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "--enable-native-access=ALL-UNNAMED",
                        "-cp",
                        System.getProperty("java.class.path"),
                        Writer.class.getName());
        start.environment().keySet().removeIf(name -> name.startsWith("XDG_"));
        start.environment().put("HOME", home.toString());
        run(start);

        final Path data = home.resolve(".local/share/porelo");
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(data.resolve("folder"))))
                .as("a folder the process made")
                .isEqualTo("rwx------");
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(data.resolve("file"))))
                .as("a file the process made")
                .isEqualTo("rw-------");
    }

    /** Writes without a mode of its own, as git does, after the start's guard. */
    static final class Writer {

        private Writer() {}

        public static void main(final String[] none) throws Exception {
            final XdgPaths paths = XdgPaths.current();
            PrivateFolders.fromNowOn(paths);
            Files.createDirectory(paths.data().resolve("folder"));
            Files.writeString(paths.data().resolve("file"), "x");
        }
    }

    private void run(final ProcessBuilder command) throws Exception {
        final Path said = dir.resolve("said");
        final Process process =
                command.redirectErrorStream(true).redirectOutput(said.toFile()).start();
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("ended in time").isTrue();
        assertThat(process.exitValue()).as("%s", Files.readString(said)).isZero();
    }
}
