package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Harm: a password is asked where nobody can type it, or on somebody else's terminal. */
@EnabledOnOs(OS.LINUX)
class TerminalDeviceTest {

    @Test
    void aTerminalIsNamedByItsDevice() throws IOException {
        try (RandomAccessFile terminal = new RandomAccessFile("/dev/ptmx", "rw")) {
            assertThat(TerminalDevice.of(descriptorOf(Path.of("/dev/ptmx"))))
                    .as("the open terminal %s", terminal.getFD())
                    .isEqualTo(Path.of("/dev/ptmx"));
        }
    }

    @Test
    void aFileIsNoTerminal(@TempDir final Path dir) throws IOException {
        final Path file = dir.toRealPath().resolve("file");
        try (RandomAccessFile open = new RandomAccessFile(file.toFile(), "rw")) {
            assertThat(TerminalDevice.of(descriptorOf(file)))
                    .as("the open file %s", open.getFD())
                    .isNull();
        }
    }

    private static int descriptorOf(final Path file) throws IOException {
        final List<Path> open;
        try (Stream<Path> links = Files.list(Path.of("/proc/self/fd"))) {
            open = links.toList();
        }
        for (final Path link : open) {
            // The listing's own descriptor is gone by now.
            if (Files.isSymbolicLink(link) && Files.readSymbolicLink(link).equals(file)) {
                return Integer.parseInt(link.getFileName().toString());
            }
        }
        throw new AssertionError(file + " is not open here");
    }
}
