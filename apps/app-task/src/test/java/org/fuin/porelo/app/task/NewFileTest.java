package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link NewFile}.
 *
 * <p>The harm guarded: a file that broke off looks like a whole one, or a file somebody made
 * meanwhile is lost.
 */
class NewFileTest {

    private static final byte[] CONTENT = "marker".getBytes(StandardCharsets.UTF_8);

    @TempDir Path dir;

    private static String sha256(final byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private List<Path> there() throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.toList();
        }
    }

    @Test
    void whileItIsWrittenNothingIsThereUnderItsNameAndNobodyElseCanReadIt() throws Exception {
        final Path file = dir.resolve("report");

        NewFile.make(
                file,
                6,
                sha256(CONTENT),
                out -> {
                    out.write(CONTENT, 0, 3);
                    assertThat(file).doesNotExist();
                    assertThat(there())
                            .singleElement()
                            .satisfies(
                                    part ->
                                            assertThat(
                                                            PosixFilePermissions.toString(
                                                                    Files.getPosixFilePermissions(
                                                                            part)))
                                                    .isEqualTo("rw-------"));
                    out.write(CONTENT, 3, 3);
                });

        assertThat(file).hasContent("marker");
        assertThat(there()).containsExactly(file);
    }

    @Test
    void oneThatBreaksOffOrIsNotWhatItShouldBeLeavesNothing() throws Exception {
        final Path file = dir.resolve("report");

        assertThatThrownBy(
                        () ->
                                NewFile.make(
                                        file,
                                        6,
                                        sha256(CONTENT),
                                        out -> {
                                            out.write(CONTENT, 0, 3);
                                            throw new IOException("broke off");
                                        }))
                .hasMessage("broke off");
        assertThat(there()).isEmpty();
        assertThatThrownBy(
                        () ->
                                NewFile.make(
                                        file, 6, sha256(CONTENT), out -> out.write(CONTENT, 0, 3)))
                .as("too short")
                .isInstanceOf(IOException.class);
        assertThatThrownBy(
                        () ->
                                NewFile.make(
                                        file,
                                        6,
                                        sha256(CONTENT),
                                        out ->
                                                out.write(
                                                        "mXrker".getBytes(StandardCharsets.UTF_8))))
                .as("other bytes of the same number")
                .isInstanceOf(IOException.class);
        assertThat(there()).isEmpty();
    }

    @Test
    void whatSomebodyMakesMeanwhileStaysALinkToNowhereIncluded() throws Exception {
        final Path file = dir.resolve("report");
        final String sha256 = sha256(CONTENT);

        assertThatThrownBy(
                        () ->
                                NewFile.make(
                                        file,
                                        6,
                                        sha256,
                                        out -> {
                                            out.write(CONTENT);
                                            Files.deleteIfExists(file);
                                            Files.writeString(file, "mine");
                                        }))
                .isInstanceOf(FileAlreadyExistsException.class);
        assertThat(file).hasContent("mine");

        Files.delete(file);
        assertThatThrownBy(
                        () ->
                                NewFile.make(
                                        file,
                                        6,
                                        sha256,
                                        out -> {
                                            out.write(CONTENT);
                                            Files.deleteIfExists(file);
                                            Files.createSymbolicLink(file, dir.resolve("nowhere"));
                                        }))
                .isInstanceOf(FileAlreadyExistsException.class);
        assertThat(Files.isSymbolicLink(file)).isTrue();
        assertThat(Files.exists(dir.resolve("nowhere"), LinkOption.NOFOLLOW_LINKS)).isFalse();
        assertThat(there()).containsExactly(file);
    }
}
