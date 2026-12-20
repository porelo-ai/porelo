package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.wire.RootOwnedFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The harm guarded: the person's client signing in at a port nobody set for them, at another
 * person's, or at one an account other than root wrote down.
 */
class PersonsClientPortTest {

    private static final String VALID = "{\"person\":\"alex\",\"matrix_port\":8448}\n";

    /** Every path root's, with the file type it really has. */
    private static final RootOwnedFile.Attributes ROOTS =
            path -> {
                final int type =
                        (Integer) Files.getAttribute(path, "unix:mode", LinkOption.NOFOLLOW_LINKS)
                                & 0170000;
                return Map.of("uid", 0, "mode", type | (type == 0040000 ? 0755 : 0644));
            };

    @TempDir Path dir;

    private Path file;

    @BeforeEach
    void names() {
        file = dir.resolve(PersonsClientPort.FILE);
    }

    private PersonsClientPort read(final String text) throws Exception {
        Files.writeString(file, text);
        return PersonsClientPort.read(file, ROOTS, "alex");
    }

    private PersonsClientPort readAs(final int uid, final int mode) throws Exception {
        Files.writeString(file, VALID);
        return PersonsClientPort.read(
                file,
                path -> path.equals(file) ? Map.of("uid", uid, "mode", mode) : ROOTS.read(path),
                "alex");
    }

    private void assertRefused(final PersonsClientPort answer, final String reason) {
        assertThat(answer.port()).as("a refused record gives no port").isNull();
        assertThat(answer.refused()).startsWith(file + " ").contains(reason);
    }

    @ParameterizedTest
    @ValueSource(ints = {1024, 8448, 65535})
    void theRecordsPortIsItsPersons(final int port) throws Exception {
        assertThat(read("{\"person\":\"alex\",\"matrix_port\":" + port + "}\n"))
                .isEqualTo(new PersonsClientPort(port, null));
    }

    @Test
    void anAbsentRecordGivesNoPortAndNoReason() {
        assertThat(PersonsClientPort.read(file, ROOTS, "alex"))
                .isEqualTo(new PersonsClientPort(null, null));
    }

    @Test
    void anotherPersonsRecordGivesNoPortAndNoReason() throws Exception {
        Files.writeString(file, VALID);
        assertThat(PersonsClientPort.read(file, ROOTS, "sam"))
                .isEqualTo(new PersonsClientPort(null, null));
    }

    @Test
    void aRecordRootDoesNotAloneControlIsRefused() throws Exception {
        final String words = "is not a plain file root alone can change: ";
        assertRefused(readAs(1000, 0100644), words + "Refusing " + file + ": not owned by root");
        assertRefused(readAs(0, 0100664), words + "Refusing " + file + ": writable by group");
        assertRefused(readAs(0, 0100646), words + "Refusing " + file + ": writable by group");
    }

    @Test
    void aLinkToAValidRecordIsRefused() throws Exception {
        final Path target = dir.resolve("target.json");
        Files.writeString(target, VALID);
        Files.createSymbolicLink(file, target);
        assertRefused(PersonsClientPort.read(file, ROOTS, "alex"), "not a regular file");
    }

    @Test
    void aRecordThatIsNotUtf8IsRefused() throws Exception {
        Files.write(file, new byte[] {'{', '"', (byte) 0xC3, '"', '}'});
        assertRefused(PersonsClientPort.read(file, ROOTS, "alex"), "is not UTF-8");
    }

    @Test
    void aRecordLargerThanTheLimitIsRefused() throws Exception {
        assertRefused(read(VALID + " ".repeat(64 * 1024)), "exceeds read limit");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            value = {
                "{\"person\":\"alex\",\"matrix_port\":0} | names no valid matrix_port",
                "{\"person\":\"alex\",\"matrix_port\":1023} | names no valid matrix_port",
                "{\"person\":\"alex\",\"matrix_port\":65536} | names no valid matrix_port",
                "{\"person\":\"alex\",\"matrix_port\":4294975744} | names no valid matrix_port",
                "{\"person\":\"alex\",\"matrix_port\":\"8448\"} | names no valid matrix_port",
                "{\"person\":\"alex\",\"matrix_port\":8448.0} | names no valid matrix_port",
                "{\"person\":\"alex\"} | names no valid matrix_port",
                "{\"matrix_port\":8448} | names no valid person",
                "{\"person\":7,\"matrix_port\":8448} | names no valid person",
                "{\"person\":\"alex\",\"matrix_port\":8448,\"host\":\"x\"} | names a member other than person and matrix_port",
                "{\"person\":\"alex\",\"matrix_port\":8448,\"matrix_port\":8449} | Duplicate key 'matrix_port'",
                "{\"person\":\"sam\",\"person\":\"alex\",\"matrix_port\":8448} | Duplicate key 'person'",
                "{\"person\":\"alex\",\"matrix_port\":8448} x | is not JSON",
                "[8448] | holds no object"
            })
    void eachMalformedRecordIsRefusedWithItsReason(final String text, final String reason)
            throws Exception {
        assertRefused(read(text), reason);
    }
}
