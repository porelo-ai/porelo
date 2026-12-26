package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.wire.HostSystem;
import org.junit.jupiter.api.Test;

/** Harm: an adapter fails at its start and nobody is told that a path is too long. */
class SocketLengthTest {

    private static Path ofLength(final Path folder, final int length) {
        return folder.resolve("x".repeat(length - folder.toString().length() - 1));
    }

    @Test
    void aPathTooLongIsRefusedWithItsLengthAndWhatToDo() {
        final Path folder = Path.of("/t");

        assertThatCode(() -> SocketLength.require(ofLength(folder, 102), HostSystem.MACOS))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> SocketLength.require(ofLength(folder, 103), HostSystem.MACOS))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("103 bytes")
                .hasMessageContaining("TMPDIR");
        assertThatThrownBy(() -> SocketLength.require(ofLength(folder, 107), HostSystem.WINDOWS))
                .hasMessageContaining("107 bytes")
                .hasMessageContaining("TEMP");
        assertThatThrownBy(
                        () ->
                                SocketLength.require(
                                        folder.resolve("ä".repeat(52)), HostSystem.MACOS))
                .as("the bytes count, not the letters")
                .hasMessageContaining("107 bytes");
    }

    @Test
    void theBoundIsWhatTheSystemTakes() throws Exception {
        final Path folder = Files.createTempDirectory(Path.of("/tmp"), "l");
        final int most = SocketLength.most(HostSystem.current());
        final Path longest = ofLength(folder, most);
        try {
            assertThatCode(() -> bind(longest)).doesNotThrowAnyException();
            assertThatThrownBy(() -> bind(ofLength(folder, most + 1)))
                    .as("one byte more")
                    .isInstanceOf(java.io.IOException.class);
        } finally {
            Files.deleteIfExists(longest);
            Files.deleteIfExists(folder);
        }
    }

    private static void bind(final Path socket) throws java.io.IOException {
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(socket));
        }
    }
}
