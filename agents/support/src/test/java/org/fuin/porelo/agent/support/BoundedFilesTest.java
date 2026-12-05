package org.fuin.porelo.agent.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.support.BoundedFiles.Outcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link BoundedFiles}: only a regular file within its limit is ever read. */
class BoundedFilesTest {

    private static final String LABEL = "The agent's auth.json";

    @TempDir Path directory;

    @Test
    void aRegularFileWithinTheLimitIsReadWhole() throws IOException {
        final Path file = Files.writeString(directory.resolve("auth.json"), "{\"a\":1}");
        final Instant changed = Instant.parse("2026-01-02T03:04:05Z");
        Files.setLastModifiedTime(file, FileTime.from(changed));

        final BoundedFiles.Content content = BoundedFiles.readRegular(file, 7);

        assertThat(content.outcome()).isEqualTo(Outcome.READ);
        assertThat(new String(content.bytes(), StandardCharsets.UTF_8)).isEqualTo("{\"a\":1}");
        assertThat(content.changed()).isEqualTo(changed);
    }

    @Test
    void anEmptyFileIsRead() throws IOException {
        final Path file = Files.writeString(directory.resolve("empty"), "");

        assertThat(BoundedFiles.readRegular(file, 0).outcome()).isEqualTo(Outcome.READ);
    }

    @Test
    void nothingThereIsAbsent() {
        final BoundedFiles.Content content =
                BoundedFiles.readRegular(directory.resolve("missing"), 10);

        assertThat(content.outcome()).isEqualTo(Outcome.ABSENT);
        assertThat(content.bytes()).isEmpty();
        assertThat(content.changed()).isNull();
    }

    @Test
    void aLinkToAFileIsNeverFollowed() throws IOException {

        // Prevents a link in the agent's directory from making Porelo read a file elsewhere.
        final Path other = Files.writeString(directory.resolve("other.json"), "secret-marker");
        final Path link = Files.createSymbolicLink(directory.resolve("auth.json"), other);

        final BoundedFiles.Content content = BoundedFiles.readRegular(link, 100);

        assertThat(content.outcome()).isEqualTo(Outcome.LINK);
        assertThat(content.bytes()).isEmpty();
    }

    @Test
    void aDanglingLinkIsALinkAndNotAbsent() throws IOException {

        // Prevents a link to nothing from reading as no file, when what it leads to may appear.
        final Path link =
                Files.createSymbolicLink(
                        directory.resolve("auth.json"), directory.resolve("nowhere"));

        assertThat(BoundedFiles.readRegular(link, 100).outcome()).isEqualTo(Outcome.LINK);
    }

    @Test
    void aDirectoryIsNotRegular() throws IOException {
        final Path inner = Files.createDirectory(directory.resolve("auth.json"));

        assertThat(BoundedFiles.readRegular(inner, 100).outcome()).isEqualTo(Outcome.NOT_REGULAR);
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aFifoIsRefusedWithoutWaitingForAWriter() throws Exception {

        // Prevents a named pipe from holding the read forever: opening one waits for a writer.
        final Path fifo = Fifos.make(directory.resolve("auth.json"));

        assertThat(BoundedFiles.readRegular(fifo, 100).outcome()).isEqualTo(Outcome.NOT_REGULAR);
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aFifoSwappedInAfterTheCheckIsRefusedWithoutWaitingForAWriter() throws Exception {

        // Prevents a pipe put in place between the check and the open from holding the read.
        final Path file = Files.writeString(directory.resolve("auth.json"), "{}");

        final BoundedFiles.Content content =
                BoundedFiles.readRegular(file, 100, () -> swapForFifo(file));

        assertThat(content.outcome()).isEqualTo(Outcome.UNREADABLE);
        assertThat(content.bytes()).isEmpty();
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aFifoSwappedInWithAWriterIsRefusedAfterTheOpen() throws Exception {

        // Prevents what a writer puts into a pipe from being read as the file's content.
        final Path file = Files.writeString(directory.resolve("auth.json"), "{}");

        final BoundedFiles.Content content =
                BoundedFiles.readRegular(
                        file,
                        100,
                        () -> {
                            swapForFifo(file);
                            Fifos.writeOnce(file);
                        });

        assertThat(content.outcome()).isEqualTo(Outcome.NOT_REGULAR);
        assertThat(content.bytes()).isEmpty();
    }

    @Test
    void anotherFileSwappedInAfterTheCheckIsNotRead() throws Exception {

        // Prevents a file put in place between the check and the open from being read as the one
        // checked.
        final Path file = Files.writeString(directory.resolve("auth.json"), "{}");

        final BoundedFiles.Content content =
                BoundedFiles.readRegular(
                        file,
                        100,
                        () -> {
                            try {
                                // Kept linked, so the new file cannot take the old one's inode.
                                Files.createLink(directory.resolve("kept"), file);
                                Files.delete(file);
                                Files.writeString(file, "secret-marker");
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        });

        assertThat(content.outcome()).isEqualTo(Outcome.UNREADABLE);
        assertThat(content.bytes()).isEmpty();
    }

    @Test
    void theLargestLimitStillReadsASmallFile() throws IOException {

        // Prevents the one byte read past the limit from overflowing it.
        final Path file = Files.writeString(directory.resolve("auth.json"), "abc");

        final BoundedFiles.Content content = BoundedFiles.readRegular(file, Integer.MAX_VALUE);

        assertThat(content.outcome()).isEqualTo(Outcome.READ);
        assertThat(new String(content.bytes(), StandardCharsets.UTF_8)).isEqualTo("abc");
    }

    @AfterEach
    void releaseAWaitingReader() throws IOException {
        Fifos.release(directory.resolve("auth.json"));
    }

    private void swapForFifo(final Path file) {
        try {
            Files.createLink(directory.resolve("kept"), file);
            Files.delete(file);
            Fifos.make(file);
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void aFileLargerThanTheLimitIsNotRead() throws IOException {
        final Path file = Files.writeString(directory.resolve("auth.json"), "12345678");

        final BoundedFiles.Content content = BoundedFiles.readRegular(file, 7);

        assertThat(content.outcome()).isEqualTo(Outcome.TOO_LARGE);
        assertThat(content.bytes()).isEmpty();
        assertThat(BoundedFiles.readRegular(file, 8).outcome())
                .as("exactly at the limit")
                .isEqualTo(Outcome.READ);
    }

    @Test
    void aFileThisAccountMayNotReadIsUnreadable() throws IOException {
        final Path file = Files.writeString(directory.resolve("auth.json"), "{}");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"));
        // Root reads through any mode, so there is no refusal to observe.
        assumeFalse(Files.isReadable(file), "this account reads a file of mode 000");

        assertThat(BoundedFiles.readRegular(file, 100).outcome()).isEqualTo(Outcome.UNREADABLE);
    }

    @Test
    void aNegativeLimitIsRefused() {
        assertThatThrownBy(() -> BoundedFiles.readRegular(directory.resolve("x"), -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aReadWithoutBytesCannotClaimARead() {
        assertThatThrownBy(() -> BoundedFiles.Content.without(Outcome.READ))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requireRegularGivesTheBytesOrNothingForAMissingFile() throws IOException {
        final Path file = Files.writeString(directory.resolve("auth.json"), "abc");

        assertThat(BoundedFiles.requireRegular(file, 3, LABEL))
                .hasValueSatisfying(
                        bytes ->
                                assertThat(new String(bytes, StandardCharsets.UTF_8))
                                        .isEqualTo("abc"));
        assertThat(BoundedFiles.requireRegular(directory.resolve("missing"), 3, LABEL)).isEmpty();
    }

    @Test
    void requireRegularRefusesALinkByItsLabelWithoutWhatItHolds() throws IOException {
        final Path other = Files.writeString(directory.resolve("other.json"), "secret-marker");
        final Path link = Files.createSymbolicLink(directory.resolve("auth.json"), other);

        assertThatThrownBy(() -> BoundedFiles.requireRegular(link, 100, LABEL))
                .isInstanceOf(AgentException.class)
                .hasMessage(LABEL + " must be a regular file, not a link")
                .hasNoCause();
    }

    @Test
    void requireRegularRefusesADirectory() throws IOException {
        final Path inner = Files.createDirectory(directory.resolve("auth.json"));

        assertThatThrownBy(() -> BoundedFiles.requireRegular(inner, 100, LABEL))
                .isInstanceOf(AgentException.class)
                .hasMessage(LABEL + " must be a regular file, not a link");
    }

    @Test
    void requireRegularRefusesAFileOverTheLimit() throws IOException {
        final Path file = Files.writeString(directory.resolve("auth.json"), "secret-marker");

        assertThatThrownBy(() -> BoundedFiles.requireRegular(file, 3, LABEL))
                .isInstanceOf(AgentException.class)
                .hasMessage(LABEL + " exceeds the collection size limit")
                .hasMessageNotContaining("secret-marker");
    }

    @Test
    void requireRegularRefusesAFileItCannotRead() throws IOException {
        final Path file = Files.writeString(directory.resolve("auth.json"), "{}");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"));
        assumeFalse(Files.isReadable(file), "this account reads a file of mode 000");

        assertThatThrownBy(() -> BoundedFiles.requireRegular(file, 100, LABEL))
                .isInstanceOf(AgentException.class)
                .hasMessage(LABEL + " could not be read");
    }
}
