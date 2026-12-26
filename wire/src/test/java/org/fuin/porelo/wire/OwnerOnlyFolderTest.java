package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Harm: another account reaches the socket a token is sent over. */
class OwnerOnlyFolderTest {

    private static final String OWN = "S-1-5-21-1-2-3-1001";

    private static final String OTHER = "S-1-5-21-1-2-3-1002";

    private static final WindowsCalls.Entry ALONE = new WindowsCalls.Entry(0, 3, 0x1F01FF, OWN);

    @TempDir private Path temp;

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "its calls lie in core-process")
    void aFolderIsMadeForItsOwnerAloneUnderAShortName() throws IOException {
        final Path made = OwnerOnlyFolder.create(temp, "f-");

        assertThat(made.getParent()).isEqualTo(temp);
        assertThat(made.getFileName().toString()).matches("f-[0-9a-f]{8}");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(made)))
                .isEqualTo("rwx------");
    }

    @Test
    void aNameThatIsTakenIsNeverUsed() throws IOException {
        final AtomicInteger asked = new AtomicInteger();

        final Path made =
                OwnerOnlyFolder.create(
                        temp,
                        "f-",
                        folder -> {
                            Files.createDirectory(folder);
                            if (asked.incrementAndGet() == 1) {
                                Files.createDirectory(folder);
                            }
                        });

        assertThat(asked).hasValue(2);
        assertThat(made).isDirectory();
    }

    @Test
    void windowsTakesAFolderThatNamesItsAccountAlone() throws IOException {
        final Path folder = temp.resolve("closed");

        OwnerOnlyFolder.closed(folder, reading(OWN, List.of(ALONE)));

        assertThat(folder).isDirectory();
    }

    @Test
    void windowsRefusesAnyOtherListOrOwnerAndLeavesNothing() {
        final WindowsCalls.Entry other = new WindowsCalls.Entry(0, 3, 0x1200A9, OTHER);
        for (final WindowsCalls calls :
                List.of(
                        reading(OTHER, List.of(ALONE)),
                        reading(OWN, null),
                        reading(OWN, List.of()),
                        reading(OWN, List.of(ALONE, other)),
                        reading(OWN, List.of(other)),
                        reading(OWN, List.of(new WindowsCalls.Entry(0, 0, 0x1F01FF, OWN))))) {
            final Path folder = temp.resolve("open");

            assertThatThrownBy(() -> OwnerOnlyFolder.closed(folder, calls))
                    .as("read back as %s", calls)
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("not closed to this account alone");
            assertThat(folder).doesNotExist();
        }
    }

    // Harm: an access list taken over from the folder above lets another account in past the mode.
    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "a Mac's folder has modes of POSIX")
    void aMacsFolderLosesItsAccessListBeforeItIsUsed() throws IOException {
        final Path folder = temp.resolve("closed");
        final List<List<String>> asked = new ArrayList<>();

        OwnerOnlyFolder.unlisted(
                folder,
                command -> {
                    asked.add(command);
                    return command.contains("-N") ? "" : "drwx------  2 a b 64 Jan 1 1:00 closed\n";
                });

        assertThat(asked)
                .containsExactly(
                        List.of("/bin/chmod", "-N", folder.toString()),
                        List.of("/bin/ls", "-lde", folder.toString()));
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(folder)))
                .isEqualTo("rwx------");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "a Mac's folder has modes of POSIX")
    void aMacsFolderWithAnEntryLeftOrAnUnreadListIsRefusedAndLeavesNothing() {
        final String line = "drwx------+ 2 a b 64 Jan 1 1:00 open\n";
        for (final String said : List.of(line + " 0: user:other inherited allow search\n", "")) {
            final Path folder = temp.resolve("open");

            assertThatThrownBy(
                            () ->
                                    OwnerOnlyFolder.unlisted(
                                            folder, command -> command.contains("-N") ? "" : said))
                    .as("read back as %s", said)
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("not closed to this account alone");
            assertThat(folder).doesNotExist();
        }
    }

    private static WindowsCalls reading(
            final String owner, final List<WindowsCalls.Entry> entries) {
        return new FixedWindowsCalls(OWN, new WindowsCalls.Security(owner, entries));
    }
}
