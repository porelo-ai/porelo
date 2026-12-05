package org.fuin.porelo.agent.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.TimeUnit;

/** Named pipes for the tests that a read must refuse without waiting for a writer. */
final class Fifos {

    private Fifos() {}

    /**
     * Makes a named pipe.
     *
     * @param path Where.
     * @return The path.
     */
    static Path make(final Path path) throws IOException, InterruptedException {
        final Process mkfifo = new ProcessBuilder("mkfifo", path.toString()).start();
        assertThat(mkfifo.waitFor(10, TimeUnit.SECONDS)).as("mkfifo ended").isTrue();
        assertThat(mkfifo.exitValue()).as("mkfifo's exit").isZero();
        return path;
    }

    /**
     * Starts a writer that opens the pipe, writes a harmless line and closes it, so a reader's open
     * completes at once.
     *
     * @param path The pipe.
     */
    static void writeOnce(final Path path) {
        Thread.ofPlatform()
                .daemon()
                .start(
                        () -> {
                            try (OutputStream out = Files.newOutputStream(path)) {
                                out.write("marker".getBytes(StandardCharsets.UTF_8));
                            } catch (IOException ex) {
                                // The reader refused it; nothing waits for this.
                            }
                        });
    }

    /**
     * Releases a reader a test left waiting on the pipe: an open for reading and writing counts as
     * a writer and never waits itself.
     *
     * @param path A path that may hold a pipe.
     */
    static void release(final Path path) throws IOException {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                && Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                        .isOther()) {
            try (FileChannel ignored =
                    FileChannel.open(
                            path,
                            StandardOpenOption.READ,
                            StandardOpenOption.WRITE,
                            LinkOption.NOFOLLOW_LINKS)) {
                // Opened and closed: a waiting reader sees its end.
            }
        }
    }
}
