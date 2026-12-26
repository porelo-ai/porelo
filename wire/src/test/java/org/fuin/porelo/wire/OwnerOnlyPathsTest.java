package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Harm: another account reads or replaces what decides whom this one trusts. */
class OwnerOnlyPathsTest {

    private static final String OWN = "S-1-5-21-1-2-3-1001";

    private static final String OTHER = "S-1-5-21-1-2-3-1002";

    private static final int ALL = 0x1F01FF;

    private static final WindowsCalls.Entry ALONE = new WindowsCalls.Entry(0, 0, ALL, OWN);

    @TempDir private Path temp;

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "its calls lie in core-process")
    void aFileIsMadeForItsOwnerAloneAndNeverOverAnother() throws IOException {
        final Path made = OwnerOnlyPaths.create(temp, "a-", ".b");

        assertThat(made.getFileName().toString()).matches("a-[0-9a-f]{8}\\.b");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(made)))
                .isEqualTo("rw-------");
        assertThat(OwnerOnlyPaths.holds(made)).isTrue();
        assertThatThrownBy(() -> OwnerOnlyPaths.create(made))
                .isInstanceOf(FileAlreadyExistsException.class);
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "its calls lie in core-process")
    void aFolderIsClosedAndAFileOpenToOthersIsTold() throws IOException {
        OwnerOnlyPaths.createFolder(temp.resolve("made"));
        assertThat(OwnerOnlyPaths.holds(temp.resolve("made"))).isTrue();
        assertThatThrownBy(() -> OwnerOnlyPaths.createFolder(temp.resolve("made")))
                .isInstanceOf(FileAlreadyExistsException.class);
        final Path folder = Files.createDirectory(temp.resolve("folder"));
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxr-x---"));
        assertThat(OwnerOnlyPaths.holds(folder)).isFalse();

        OwnerOnlyPaths.close(folder);

        assertThat(OwnerOnlyPaths.holds(folder)).isTrue();
        assertThat(OwnerOnlyPaths.owned(folder)).isTrue();
        assertThat(OwnerOnlyPaths.owned(Path.of("/"))).as("root's").isFalse();
    }

    @Test
    void windowsTakesOneEntryOfThisAccountAlone() {
        for (final int flags : new int[] {0, 0x3, 0x10, 0x13}) {
            assertThat(holds(OWN, List.of(new WindowsCalls.Entry(0, flags, ALL, OWN))))
                    .as("with the flags %s", flags)
                    .isTrue();
        }
    }

    @Test
    void windowsRefusesAnyOtherListOrOwner() {
        assertThat(holds(OTHER, List.of(ALONE))).as("another owner").isFalse();
        assertThat(holds(OWN, null)).as("no list lets everybody in").isFalse();
        assertThat(holds(OWN, List.of())).as("an empty list").isFalse();
        assertThat(holds(OWN, List.of(ALONE, new WindowsCalls.Entry(0, 0, 0x1200A9, OTHER))))
                .as("another account may read it")
                .isFalse();
        assertThat(holds(OWN, List.of(new WindowsCalls.Entry(0, 0, ALL, OTHER)))).isFalse();
        assertThat(holds(OWN, List.of(new WindowsCalls.Entry(1, 0, ALL, OWN))))
                .as("an entry that denies")
                .isFalse();
        assertThat(holds(OWN, List.of(new WindowsCalls.Entry(0, 0xB, ALL, OWN))))
                .as("an entry for what is made in it alone")
                .isFalse();
    }

    // Harm: a file opened by another account before it is closed stays open to them.
    @Test
    void aFileOfWindowsIsClosedInAClosedFolderBeforeItIsInItsPlace() throws IOException {
        final Path file = temp.resolve("closed");
        final List<Path> closed = new ArrayList<>();

        OwnerOnlyPaths.create(
                file, calls(new WindowsCalls.Security(OWN, List.of(ALONE)), closed, file));

        assertThat(file).isRegularFile();
        assertThat(closed).singleElement().isNotEqualTo(file);
        assertThat(temp)
                .as("nothing else is left")
                .isDirectoryNotContaining(each -> !each.equals(file));
    }

    @Test
    void aFileOfWindowsThatStaysOpenNeverComesToItsPlace() {
        final Path file = temp.resolve("open");
        final List<Path> closed = new ArrayList<>();

        assertThatThrownBy(
                        () ->
                                OwnerOnlyPaths.create(
                                        file,
                                        calls(new WindowsCalls.Security(OWN, null), closed, file)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("not closed to this account alone");
        assertThat(closed).hasSize(1);
        assertThat(temp).isEmptyDirectory();
    }

    @Test
    void aFileThatCameMeanwhileIsNeverReplaced() throws IOException {
        final Path file = temp.resolve("taken");
        final WindowsCalls calls =
                calls(new WindowsCalls.Security(OWN, List.of(ALONE)), new ArrayList<>(), file);

        assertThatThrownBy(
                        () ->
                                OwnerOnlyPaths.create(
                                        file,
                                        new Meanwhile(
                                                calls, () -> Files.writeString(file, "other"))))
                .isInstanceOf(FileAlreadyExistsException.class);
        assertThatThrownBy(() -> OwnerOnlyPaths.create(file, calls))
                .isInstanceOf(FileAlreadyExistsException.class);

        assertThat(file).hasContent("other");
        assertThat(temp).isDirectoryNotContaining(each -> !each.equals(file));
    }

    // Harm: the access list of the folder above lets another account in past a Mac file's mode.
    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "a Mac's file has modes of POSIX")
    void aMacsFileIsMadeInAFolderWithoutAnAccessListAndNeverOverAnother() throws IOException {
        final Path file = temp.resolve("made");
        final List<String> asked = new ArrayList<>();

        OwnerOnlyPaths.create(
                file,
                command -> {
                    asked.add(command.get(0) + " " + command.get(1));
                    assertThat(file).doesNotExist();
                    return command.contains("-N") ? "" : "drwx------  2 a b 64 Jan 1 1:00 x\n";
                });

        assertThat(asked).containsExactly("/bin/chmod -N", "/bin/ls -lde");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
                .isEqualTo("rw-------");
        final Path taken = temp.resolve("taken");
        assertThatThrownBy(
                        () ->
                                OwnerOnlyPaths.create(
                                        taken,
                                        command -> {
                                            Files.writeString(taken, "other");
                                            return command.contains("-N") ? "" : "drwx------ x\n";
                                        }))
                .isInstanceOf(FileAlreadyExistsException.class);
        assertThat(taken).hasContent("other");
        assertThat(temp)
                .isDirectoryNotContaining(each -> !each.equals(file) && !each.equals(taken));
    }

    @Test
    void anAccessListOfAMacThatLetsAnybodyInIsTold() throws IOException {
        final String line = "-rw-------+ 1 a b 64 Jan 1 1:00 x\n";
        for (final String right : List.of("read", "write", "search,file_inherit")) {
            assertThat(letsNobodyIn(line + " 0: user:other allow " + right + "\n"))
                    .as(right)
                    .isFalse();
        }
        assertThat(letsNobodyIn(line + " 0: group:everyone deny delete\n")).isTrue();
        assertThat(letsNobodyIn(line)).isTrue();
        assertThatThrownBy(() -> letsNobodyIn("")).isInstanceOf(IOException.class);
    }

    private boolean letsNobodyIn(final String said) throws IOException {
        return MacAccess.letsNobodyIn(temp, command -> said);
    }

    @Test
    void whatWindowsItselfOrAnAdministratorMadeIsNoStrangers() {
        assertThat(OwnerOnlyPaths.owned(OWN, OWN)).isTrue();
        assertThat(OwnerOnlyPaths.owned(OWN, "S-1-5-18")).isTrue();
        assertThat(OwnerOnlyPaths.owned(OWN, "S-1-5-32-544")).isTrue();
        assertThat(OwnerOnlyPaths.owned(OWN, OTHER)).isFalse();
    }

    @Test
    void aProgramWithoutTheCallClosesNothing() {
        final WindowsCalls without =
                new FixedWindowsCalls(OWN, new WindowsCalls.Security(OWN, null));

        assertThatThrownBy(() -> without.close(temp))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("cannot close");
    }

    private static boolean holds(final String owner, final List<WindowsCalls.Entry> entries) {
        return OwnerOnlyPaths.holds(OWN, new WindowsCalls.Security(owner, entries));
    }

    /** What the calls answer for a file; a folder is closed. */
    private static WindowsCalls calls(
            final WindowsCalls.Security read, final List<Path> closed, final Path place) {
        final FixedWindowsCalls fixed = new FixedWindowsCalls(OWN, read);
        return new WindowsCalls() {
            @Override
            public String account() {
                return OWN;
            }

            @Override
            public Security security(final Path file) {
                assertThat(place).as("not in its place yet").doesNotExist();
                return Files.isDirectory(file)
                        ? new Security(OWN, List.of(new Entry(0, 0x3, ALL, OWN)))
                        : read;
            }

            @Override
            public void createClosed(final Path folder) throws IOException {
                fixed.createClosed(folder);
            }

            @Override
            public void close(final Path path) {
                closed.add(path);
            }

            @Override
            public void hold(final Process process, final long bytes) {
                fixed.hold(process, bytes);
            }
        };
    }

    /** The calls, with something done as a file is closed. */
    private record Meanwhile(WindowsCalls calls, Doing doing) implements WindowsCalls {

        interface Doing {
            Object now() throws IOException;
        }

        @Override
        public String account() throws IOException {
            return calls.account();
        }

        @Override
        public Security security(final Path file) throws IOException {
            final Security read = calls.security(file);
            if (!Files.isDirectory(file)) {
                doing.now();
            }
            return read;
        }

        @Override
        public void createClosed(final Path folder) throws IOException {
            calls.createClosed(folder);
        }

        @Override
        public void close(final Path path) throws IOException {
            calls.close(path);
        }

        @Override
        public void hold(final Process process, final long bytes) throws IOException {
            calls.hold(process, bytes);
        }
    }
}
