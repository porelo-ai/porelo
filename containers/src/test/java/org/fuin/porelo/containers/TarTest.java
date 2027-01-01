package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.archive.Archive;
import org.fuin.porelo.core.archive.TarEntry;
import org.fuin.porelo.core.archive.TarReader;
import org.fuin.porelo.core.archive.TarWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The archives a build sends and gets, written anew in one form. */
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
    void theSizeOfAnExtensionIsWhereTheContentEnds() throws IOException {
        // Harm: two readers see two files, and the hidden one is what the container gets.
        final byte[] archive =
                new Archive()
                        .extension("size", "512")
                        .head('0', "one", "", 0644, 0, "ustar\00000")
                        .raw(new Archive().folder("hidden").open())
                        .file("two", "marker")
                        .ended();

        assertThat(read(anew(archive))).extracting(TarEntry::name).containsExactly("one", "two");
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
