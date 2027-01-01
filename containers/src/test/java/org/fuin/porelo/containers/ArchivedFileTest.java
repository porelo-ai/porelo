package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.List;
import org.fuin.porelo.core.archive.Archive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Tests for {@link ArchivedFile}.
 *
 * <p>The harm guarded: something else than the one file asked for comes out of a task as that file,
 * or more bytes of it than are allowed.
 */
class ArchivedFileTest {

    private final ByteArrayOutputStream content = new ByteArrayOutputStream();

    private ArchivedFile read(final byte[] archive, final long most) throws IOException {
        return ArchivedFile.read(new ByteArrayInputStream(archive), null, most, content);
    }

    @Test
    void aFileOfAnotherNameThanTheOneMeantIsRefusedBeforeAByteOfItIsRead() throws IOException {
        final byte[] other = new Archive().file("xy.txt", "marker").ended();
        final byte[] folder = new Archive().entry('5', "xy", "", 0755, new byte[0]).ended();
        // The two bytes of an u with two dots in UTF-8, as podman writes a name.
        final byte[] meant =
                new Archive().extension("path", "a/x*\u00c3\u00bc.txt").file("x", "marker").ended();

        for (final byte[] archive : List.of(other, folder)) {
            assertThatThrownBy(
                            () ->
                                    ArchivedFile.read(
                                            new ByteArrayInputStream(archive), "x*", 100, content))
                    .isInstanceOf(ArchivedFile.OtherName.class);
        }
        assertThat(content.size()).isZero();

        ArchivedFile.read(new ByteArrayInputStream(meant), "x*\u00fc.txt", 100, content);
        assertThat(content.toString()).isEqualTo("marker");
    }

    @Test
    void oneFileComesOutByteForByteWithItsHash() throws IOException {
        final ArchivedFile read = read(new Archive().file("../../x", "marker").ended(), 6);

        assertThat(content.toString()).isEqualTo("marker");
        assertThat(read)
                .isEqualTo(
                        new ArchivedFile(
                                6,
                                "ed5b8120601641c516d02ed9dc643a59648524248d5e2af877da39ea253c723e"));
    }

    @Test
    void aFileAboveTheLimitIsRefusedBeforeAByteOfItIsRead() {
        assertThatThrownBy(() -> read(new Archive().file("x", "marker").ended(), 5))
                .isInstanceOfSatisfying(
                        ArchivedFile.TooLarge.class, ex -> assertThat(ex.bytes()).isEqualTo(6));
        assertThat(content.size()).isZero();
    }

    @ParameterizedTest
    @CsvSource({"5,FOLDER", "6,PIPE", "3,DEVICE", "4,DEVICE", "2,OTHER", "1,OTHER"})
    void whatIsNoPlainFileIsNamed(final char type, final ArchivedFile.Kind kind) {
        final byte[] archive =
                new Archive().entry(type, "x", "/etc/passwd", 0644, new byte[0]).ended();

        assertThatThrownBy(() -> read(archive, 100))
                .isInstanceOfSatisfying(
                        ArchivedFile.NotPlain.class, ex -> assertThat(ex.kind()).isEqualTo(kind));
    }

    @Test
    void aSecondEntryIsRefused() {
        assertThatThrownBy(
                        () -> read(new Archive().file("x", "marker").file("y", "2").ended(), 100))
                .isInstanceOf(IOException.class);
    }

    @Test
    void aSparseFileIsRefusedAndNotTakenWithoutItsHoles() {
        assertThatThrownBy(
                        () ->
                                read(
                                        new Archive()
                                                .extension("GNU.sparse.realsize", "9")
                                                .file("x", "marker")
                                                .ended(),
                                        100))
                .isInstanceOf(IOException.class);
    }

    @Test
    void anArchiveThatEndsEarlyIsNoFile() {
        assertThatThrownBy(
                        () ->
                                read(
                                        new Archive()
                                                .head('0', "x", "", 0644, 9000, "ustar\00000")
                                                .open(),
                                        10_000))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> read(new byte[0], 100)).isInstanceOf(EOFException.class);
    }

    @Test
    void anAttributeBesideTheContentDoesNotKeepTheFileIn() throws IOException {
        read(
                new Archive()
                        .extension("SCHILY.xattr.user.origin", "https://example.com")
                        .file("x", "marker")
                        .ended(),
                100);

        assertThat(content.toString()).isEqualTo("marker");
    }
}
