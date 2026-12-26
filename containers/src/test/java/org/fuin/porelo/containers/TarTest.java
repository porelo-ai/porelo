package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** The archives a build sends and gets: one meaning each, or refused. */
class TarTest {

    @TempDir Path dir;

    private static List<TarEntry> read(final byte[] archive) throws IOException {
        final TarReader reader = new TarReader(new ByteArrayInputStream(archive));
        final List<TarEntry> entries = new ArrayList<>();
        TarEntry entry;
        while ((entry = reader.next()) != null) {
            entries.add(entry);
        }
        return entries;
    }

    private static byte[] anew(final byte[] archive) throws IOException {
        final TarReader reader = new TarReader(new ByteArrayInputStream(archive));
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final TarWriter writer = new TarWriter(out);
        final byte[] buffer = new byte[100];
        TarEntry entry;
        while ((entry = reader.next()) != null) {
            writer.put(entry);
            int read;
            while ((read = reader.read(buffer)) >= 0) {
                writer.write(buffer, read);
            }
        }
        writer.end();
        return out.toByteArray();
    }

    @Test
    void anEntryIsReadWithWhatItsExtensionsSay() throws IOException {
        final String name = "n".repeat(150) + "/\u00c3\u00a4";

        assertThat(
                        read(
                                new Archive()
                                        .extension("path", name)
                                        .extension("mtime", "1700000000.25")
                                        .extension("atime", "3")
                                        .file("short", "marker")
                                        .folder("folder/")
                                        .entry('2', "link", "/etc/passwd", 0777, new byte[0])
                                        .ended()))
                .containsExactly(
                        new TarEntry(
                                name, TarEntry.Kind.FILE, 0644, 1234, 1234, 6, 1_700_000_000, ""),
                        new TarEntry(
                                "folder",
                                TarEntry.Kind.FOLDER,
                                0755,
                                1234,
                                1234,
                                0,
                                1_610_612_736,
                                ""),
                        new TarEntry(
                                "link",
                                TarEntry.Kind.LINK,
                                0777,
                                1234,
                                1234,
                                0,
                                1_610_612_736,
                                "/etc/passwd"));
    }

    @Test
    void theSizeOfAnExtensionIsWhereTheContentEnds() throws IOException {
        // Harm: two readers see two files, and the hidden one is what the container gets.
        final byte[] archive =
                new Archive()
                        .extension("size", "512")
                        .head('0', "one", "", 0644, 0, "ustar\00000")
                        .raw(new Archive().folder("hidden").open())
                        .file("two", "marker")
                        .ended();

        assertThat(read(archive)).extracting(TarEntry::name).containsExactly("one", "two");
        assertThat(read(anew(archive))).extracting(TarEntry::name).containsExactly("one", "two");
    }

    static Stream<Arguments> refused() throws IOException {
        final ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
            gzip.write(new Archive().file("one", "marker").ended());
        }
        final byte[] damaged = new Archive().file("one", "marker").ended();
        damaged[0] = 'x';
        final Archive heads = new Archive();
        for (int i = 0; i < 2100; i++) {
            heads.entry('x', "pax", "", 0, new byte[0]);
        }
        return Stream.of(
                Arguments.of("compressed with gzip", compressed.toByteArray()),
                Arguments.of("damaged", damaged),
                Arguments.of("larger than", heads.file("one", "marker").ended()),
                Arguments.of("ends early", new Archive().file("one", "marker").open()),
                Arguments.of("ends early", new byte[0]),
                Arguments.of(
                        "ends early",
                        new Archive().head('0', "one", "", 0644, 9999, "ustar\00000").ended()),
                Arguments.of(
                        "follows its end",
                        new Archive()
                                .file("one", "marker")
                                .raw(new byte[1024])
                                .file("two", "marker")
                                .ended()),
                Arguments.of("a form", new Archive().head('0', "one", "", 0, 0, "").ended()),
                Arguments.of("a kind", new Archive().entry('S', "one", "", 0, new byte[0]).ended()),
                Arguments.of(
                        "GNU.sparse.size is not taken",
                        new Archive()
                                .extension("GNU.sparse.size", "9")
                                .file("one", "marker")
                                .ended()),
                Arguments.of(
                        "SCHILY.xattr.security.capability is not taken",
                        new Archive()
                                .extension("SCHILY.xattr.security.capability", "x")
                                .file("one", "marker")
                                .ended()),
                Arguments.of(
                        "path is not taken",
                        new Archive()
                                .entry(
                                        'g',
                                        "pax",
                                        "",
                                        0,
                                        Archive.latin(Archive.record("path", "all")))
                                .file("one", "marker")
                                .ended()),
                Arguments.of(
                        "named twice",
                        new Archive()
                                .extension("path", "two")
                                .entry('L', "long", "", 0, Archive.latin("three\0"))
                                .file("one", "marker")
                                .ended()),
                Arguments.of(
                        "given twice",
                        new Archive()
                                .entry(
                                        'x',
                                        "pax",
                                        "",
                                        0,
                                        Archive.latin(
                                                Archive.record("size", "1")
                                                        + Archive.record("size", "2")))
                                .file("one", "marker")
                                .ended()),
                Arguments.of(
                        "a NUL",
                        new Archive().extension("path", "a\0b").file("one", "marker").ended()),
                Arguments.of("no name", new Archive().file("", "marker").ended()),
                Arguments.of(
                        "cannot be read",
                        new Archive()
                                .entry('x', "pax", "", 0, Archive.latin("99 path=a\n"))
                                .file("one", "marker")
                                .ended()),
                Arguments.of("within an entry", new Archive().extension("path", "two").ended()),
                Arguments.of(
                        "a size it cannot have",
                        new Archive().entry('5', "one", "", 0, Archive.latin("marker")).ended()),
                Arguments.of(
                        "larger than",
                        new Archive().head('L', "long", "", 0, 2 << 20, "ustar  \0").ended()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void refused(final String why, final byte[] archive) {
        assertThatThrownBy(() -> read(archive))
                .isInstanceOf(Refused.class)
                .hasMessageStartingWith("the archive is refused: ")
                .hasMessageContaining(why);
    }

    @Test
    void whatIsWrittenAnewIsReadByTheSystemsOwnTar() throws Exception {
        final String name = "folder/" + "n".repeat(120);
        final Path archive = dir.resolve("archive.tar");
        Files.write(
                archive,
                anew(
                        new Archive()
                                .folder("folder")
                                .extension("path", name)
                                .file("short", "x".repeat(1000))
                                .extension("linkpath", name)
                                .entry('2', "link", "short", 0777, new byte[0])
                                .ended()));

        final Process tar =
                new ProcessBuilder("tar", "-x", "-f", archive.toString(), "-C", dir.toString())
                        .redirectErrorStream(true)
                        .start();
        assertThat(new String(tar.getInputStream().readAllBytes())).isEmpty();
        assertThat(tar.waitFor()).isZero();
        assertThat(dir.resolve("link")).hasContent("x".repeat(1000)).isSymbolicLink();
    }

    @Test
    void aNumberTooLargeForDigitsIsWrittenInBytesAndReadBack() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final TarEntry large =
                new TarEntry("large", TarEntry.Kind.FILE, 0600, 3_000_000, 1, 1L << 40, 5, "");
        new TarWriter(out).put(large);

        assertThat(new TarReader(new ByteArrayInputStream(out.toByteArray())).next())
                .isEqualTo(large);
    }
}
