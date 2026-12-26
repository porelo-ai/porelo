package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.wire.ProgramWriters.Place;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Harm: a program somebody else could have changed is started and given a token. */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason =
                "its programs have modes of POSIX; the trial of a real adapter asks Windows")
class ProgramWritersTest {

    private static final String OWN = "S-1-5-21-1-2-3-1001";

    private static final String ANYBODY = "S-1-5-11";

    private static final String SYSTEM = "S-1-5-18";

    private static final int EVERYTHING = 0x1F01FF;

    private static final int READING = 0x1200A9;

    @TempDir private Path temp;

    private Path folder;

    private Path program;

    @BeforeEach
    void install() throws IOException {
        folder = Files.createDirectories(temp.toRealPath().resolve("up/app"));
        program = Files.writeString(folder.resolve("adapter"), "");
        for (final Path each : List.of(program, folder, folder.getParent())) {
            Files.setPosixFilePermissions(each, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    /** A Mac whose account is this one, where the account 502 is an administrator. */
    private static MacAccess mac(final String list) throws IOException {
        return new MacAccess(
                command ->
                        switch (command.get(1)) {
                            case "-u" -> ownUid() + "\n";
                            case "-G" -> command.get(2).equals("502") ? "20 12 80\n" : "20 12\n";
                            default -> "drwxr-xr-x+ 2 a b 1 Jan 1 1:00 x\n" + list;
                        });
    }

    // Harm: a question of the system that stalls holds the search for adapters for good.
    @Test
    void aProgramThatKeepsItsOutputOpenPastItsTimeIsEnded() {
        final long from = System.nanoTime();

        assertThatThrownBy(
                        () ->
                                MacAccess.asked(
                                        List.of("/bin/sh", "-c", "exec sleep 20"),
                                        Duration.ofSeconds(1)))
                .isInstanceOf(IOException.class)
                .hasMessage("/bin/sh gave no answer");

        assertThat(Duration.ofNanos(System.nanoTime() - from)).isLessThan(Duration.ofSeconds(15));
    }

    private static long ownUid() throws IOException {
        final Path made = Files.createTempFile("own", "");
        try {
            return ((Number) Files.getAttribute(made, "unix:uid")).longValue();
        } finally {
            Files.delete(made);
        }
    }

    /** Judges what lies below the test's own folder, since the way above it is the machine's. */
    private String onAMac(final String list) throws IOException {
        final MacAccess mac = mac(list);
        return ProgramWriters.refusal(
                program,
                (step, place) ->
                        step.startsWith(folder.getParent()) ? mac.fault(step, place) : null,
                "Move it.");
    }

    @Test
    void aMacTakesAProgramOnlyItsOwnerMayWrite() throws IOException {
        assertThat(onAMac("")).isNull();
    }

    @ParameterizedTest
    @CsvSource({
        "adapter, rwxr-xrwx, every account",
        "'', rwxr-xrwx, every account",
        "'', rwxrwxr-x, its group",
        ".., rwxr-xrwx, every account",
        ".., rwxrwxr-x, its group"
    })
    void aMacRefusesAStepOthersMayWriteAndNamesIt(
            final String step, final String mode, final String who) throws IOException {
        final Path open = folder.resolve(step).normalize();
        Files.setPosixFilePermissions(open, PosixFilePermissions.fromString(mode));

        assertThat(onAMac("")).startsWith(open + " can be changed by others: " + who);
    }

    @Test
    void aMacRefusesAnAccessListThatLetsSomebodyWrite() throws IOException {
        assertThat(onAMac(" 0: group:everyone deny delete\n")).isNull();
        assertThat(onAMac(" 0: user:bob allow list,search\n")).isNull();
        assertThat(onAMac(" 0: user:bob inherited allow list,add_file,search\n"))
                .contains("user:bob");
    }

    @Test
    void aMacTakesTheOwnersItTrustsAndTheGroupOfAdministratorsOnApplicationsAlone()
            throws IOException {
        final MacAccess mac = mac("");
        final Path applications = Path.of("/Applications");

        assertThat(mac.fault(applications, 0, 80, 0775)).isNull();
        assertThat(mac.fault(applications, 0, 20, 0775)).contains("its group");
        assertThat(mac.fault(applications.resolve("A.app"), 0, 80, 0775)).contains("its group");
        assertThat(mac.fault(applications.resolve("A.app"), 502, 80, 0755)).isNull();
        assertThat(mac.fault(applications.resolve("A.app"), 503, 80, 0755)).contains("503");
    }

    @Test
    void aLinkOnTheWayIsRefused() throws IOException {
        final Path link = Files.createSymbolicLink(temp.toRealPath().resolve("link"), folder);

        assertThat(
                        ProgramWriters.refusal(
                                link.resolve("adapter"), (step, place) -> null, "Move it."))
                .startsWith(link + " is a link");
    }

    @Test
    void whatCannotBeReadIsRefused() {
        assertThat(
                        ProgramWriters.refusal(
                                program,
                                (step, place) -> {
                                    if (place == Place.ABOVE) {
                                        throw new IOException("denied");
                                    }
                                    return null;
                                },
                                "Move it."))
                .contains(folder.getParent().toString())
                .contains("cannot be read")
                .contains("denied");
        assertThat(ProgramWriters.refusal(folder.resolve("missing"), HostSystem.LINUX))
                .contains("cannot be read");
        assertThat(ProgramWriters.refusal(program, HostSystem.WINDOWS))
                .as("a program that brings no calls of Windows")
                .contains("cannot be read");
    }

    private static WindowsCalls.Entry allow(final String who, final int rights) {
        return new WindowsCalls.Entry(0, 0, rights, who);
    }

    private static String onWindows(
            final Place place, final String owner, final List<WindowsCalls.Entry> entries)
            throws IOException {
        final WindowsCalls calls =
                new FixedWindowsCalls(OWN, new WindowsCalls.Security(owner, entries));
        return WindowsAccess.of(calls).fault(Path.of("x"), place);
    }

    @Test
    void windowsTakesWhatItsOwnAccountsAloneMayWrite() throws IOException {
        for (final String owner :
                Set.of(
                        OWN,
                        SYSTEM,
                        "S-1-5-32-544",
                        "S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464")) {
            assertThat(
                            onWindows(
                                    Place.PROGRAM,
                                    owner,
                                    List.of(allow(owner, EVERYTHING), allow(ANYBODY, READING))))
                    .as("owned by %s", owner)
                    .isNull();
        }
    }

    @ParameterizedTest
    @CsvSource({
        "0x2",
        "0x4",
        "0x10",
        "0x40",
        "0x100",
        "0x10000",
        "0x40000",
        "0x80000",
        "0x10000000",
        "0x40000000"
    })
    void windowsRefusesEveryRightThatChangesSomething(final String right) throws IOException {
        for (final Place place : List.of(Place.PROGRAM, Place.ABOVE)) {
            assertThat(
                            onWindows(
                                    place,
                                    SYSTEM,
                                    List.of(
                                            allow(SYSTEM, EVERYTHING),
                                            allow(ANYBODY, Integer.decode(right)))))
                    .contains(ANYBODY);
        }
    }

    @Test
    void windowsLetsAnybodyMakeFoldersAtTheTopOfADriveAndNothingElse() throws IOException {
        assertThat(onWindows(Place.TOP, SYSTEM, List.of(allow(ANYBODY, 0x4)))).isNull();
        assertThat(onWindows(Place.TOP, SYSTEM, List.of(allow(ANYBODY, 0x40)))).isNotNull();
        assertThat(
                        onWindows(
                                Place.TOP,
                                SYSTEM,
                                List.of(new WindowsCalls.Entry(0, 0xB, EVERYTHING, ANYBODY))))
                .as("an entry for what is made below, not for the drive")
                .isNull();
    }

    @Test
    void windowsRefusesAStrangerAsOwnerNoListAnEmptyOneAndAnEntryItDoesNotJudge()
            throws IOException {
        final List<WindowsCalls.Entry> closed = List.of(allow(OWN, EVERYTHING));

        assertThat(onWindows(Place.ABOVE, "S-1-5-21-1-2-3-1002", closed)).contains("belongs to");
        assertThat(onWindows(Place.ABOVE, OWN, null)).contains("no access list");
        assertThat(onWindows(Place.ABOVE, OWN, List.of())).contains("empty");
        assertThat(
                        onWindows(
                                Place.ABOVE,
                                OWN,
                                List.of(closed.get(0), new WindowsCalls.Entry(9, 0, READING, ""))))
                .contains("kind 9");
        assertThat(
                        onWindows(
                                Place.ABOVE,
                                OWN,
                                List.of(new WindowsCalls.Entry(1, 0, EVERYTHING, ANYBODY))))
                .as("an entry that denies")
                .isNull();
    }

    /** A Windows with a way to a package like the one it installs itself. */
    private WindowsCalls withPackage(final Path named) {
        return new PackageWindowsCalls(OWN, folder.getParent(), Optional.ofNullable(named));
    }

    @Test
    void anAdapterInTheRunningProgramsOwnPackageIsTakenWithWindowsOwnEntries() throws IOException {
        assertThat(ProgramWriters.windows(program, withPackage(folder.getParent()))).isNull();
    }

    @Test
    void aProgramWithoutAPackageGetsNoException() throws IOException {
        assertThat(ProgramWriters.windows(program, withPackage(null))).contains("kind 9");
        assertThat(ProgramWriters.windows(program, withPackage(temp.resolve("missing"))))
                .as("a folder that is not there")
                .contains("kind 9");
    }

    @Test
    void whatWindowsCannotBeAskedCountsAsNotPackaged() throws IOException {
        final WindowsCalls failing =
                new PackageWindowsCalls(OWN, folder.getParent(), Optional.empty()) {
                    @Override
                    public Optional<Path> runningPackage() throws IOException {
                        throw new IOException("no such function");
                    }
                };

        assertThat(ProgramWriters.windows(program, failing)).contains("kind 9");
    }

    @Test
    void aFolderThatIsOnlyCalledWindowsAppsIsRefused() throws IOException {
        final Path called = Files.createDirectories(temp.toRealPath().resolve("WindowsApps/app"));
        final Path file = Files.writeString(called.resolve("adapter"), "");

        assertThat(
                        ProgramWriters.windows(
                                file,
                                new PackageWindowsCalls(OWN, called.getParent(), Optional.empty())))
                .contains("kind 9");
    }

    @Test
    void anAdapterOutsideThePackageIsRefusedAlthoughTheProgramIsPackaged() throws IOException {
        final Path other = Files.createDirectories(folder.resolveSibling("app-other"));
        final Path file = Files.writeString(other.resolve("adapter"), "");

        assertThat(ProgramWriters.windows(file, withPackage(folder)))
                .as("beside the package, its path beginning with the same letters")
                .contains("kind 9");
    }

    @Test
    void noLinkLeadsOutOfThePackageOrIntoIt() throws IOException {
        final Path outside = Files.createDirectories(folder.resolveSibling("outside"));
        Files.writeString(outside.resolve("adapter"), "");
        final Path out = Files.createSymbolicLink(folder.resolve("out"), outside);
        final Path in = Files.createSymbolicLink(folder.resolveSibling("in"), folder);

        assertThat(ProgramWriters.windows(out.resolve("adapter"), withPackage(folder)))
                .contains("kind 9");
        assertThat(ProgramWriters.windows(in.resolve("adapter"), withPackage(folder)))
                .contains("kind 9");
    }

    @Test
    void inThePackageWhoeverElseMayWriteIsRefusedAsEverywhere() throws IOException {
        for (final WindowsCalls.Entry entry :
                List.of(
                        allow(ANYBODY, 0x2),
                        new WindowsCalls.Entry(9, 0, 0x2, ""),
                        new WindowsCalls.Entry(10, 0, READING, ""),
                        new WindowsCalls.Entry(5, 0, READING, ""))) {
            final WindowsCalls calls =
                    new PackageWindowsCalls(
                            OWN, folder.getParent(), Optional.of(folder.getParent())) {
                        @Override
                        public Security security(final Path file) {
                            return file.equals(folder)
                                    ? new Security(
                                            SYSTEM, List.of(allow(SYSTEM, EVERYTHING), entry))
                                    : super.security(file);
                        }
                    };

            assertThat(ProgramWriters.windows(program, calls))
                    .as("an entry %s", entry)
                    .startsWith(folder + " can be changed by others");
        }
    }

    /** Windows puts this one on packages of its own alone, where no adapter of Porelo's lies. */
    @Test
    void inThePackageTheTrustLabelOfWindowsIsRefusedAsAnyOtherAccount() throws IOException {
        final WindowsCalls calls =
                new PackageWindowsCalls(OWN, folder.getParent(), Optional.of(folder.getParent())) {
                    @Override
                    public Security security(final Path file) {
                        return file.equals(folder)
                                ? new Security(
                                        SYSTEM,
                                        List.of(
                                                allow(SYSTEM, EVERYTHING),
                                                allow("S-1-19-512-4096", 0x1D01A9)))
                                : super.security(file);
                    }
                };

        assertThat(ProgramWriters.windows(program, calls))
                .startsWith(folder + " can be changed by others")
                .contains("S-1-19-512-4096");
    }

    /** Below one folder, that included, everything has a package's entries; above, an open list. */
    private static class PackageWindowsCalls implements WindowsCalls {

        private final String account;

        private final Path place;

        private final Optional<Path> named;

        PackageWindowsCalls(final String account, final Path place, final Optional<Path> named) {
            this.account = account;
            this.place = place;
            this.named = named;
        }

        @Override
        public String account() {
            return account;
        }

        @Override
        public Optional<Path> runningPackage() throws IOException {
            return named;
        }

        @Override
        public Security security(final Path file) {
            return new Security(
                    SYSTEM,
                    file.startsWith(place)
                            ? List.of(allow(SYSTEM, EVERYTHING), new Entry(9, 0, READING, ""))
                            : List.of(allow(ANYBODY, EVERYTHING)));
        }

        @Override
        public void createClosed(final Path made) {
            throw new UnsupportedOperationException("makes nothing");
        }

        @Override
        public void hold(final Process process, final long bytes) {
            throw new UnsupportedOperationException("holds nothing");
        }
    }
}
