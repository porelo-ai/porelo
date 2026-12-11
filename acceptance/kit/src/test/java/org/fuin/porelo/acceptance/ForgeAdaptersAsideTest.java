package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.machines.Ssh;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for setting the account's other forge adapters aside, in a home of the test's own, with a
 * {@code porelo} that only prints a listing.
 */
class ForgeAdaptersAsideTest {

    /** Built in, a real review adapter, the stub, a refused one and a messaging transport. */
    private static final String LISTING =
            """
            {"adapters":[
             {"adapter":"git","builtIn":true,"description":{"adapter":"git","services":[{"name":"git"}]}},
             {"adapter":"forge-a","builtIn":false,"description":{"adapter":"forge-a","services":[{"name":"review"},{"name":"build"}]}},
             {"adapter":"stub-forge","builtIn":false,"description":{"adapter":"stub-forge","services":[{"name":"review"}]}},
             {"adapter":"forge-b","builtIn":false,"description":null,"refused":"too slow"},
             {"adapter":"transport-c","builtIn":false,"description":{"adapter":"transport-c","services":[{"name":"transport"}]}}
            ]}
            """;

    @TempDir Path home;

    private Path adapters;

    private Path packaged;

    private Local local;

    @BeforeEach
    void anAccountWithRealForgeAdapters() throws IOException {
        adapters = home.resolve("data/porelo/adapters");
        packaged = home.resolve("packaged");
        Files.createDirectories(packaged);
        for (final String name : List.of("forge-a", "stub-forge", "forge-b", "transport-c")) {
            Files.createDirectories(adapters.resolve(name));
            Files.writeString(adapters.resolve(name).resolve("adapter"), name);
        }
        final Path bin = Files.createDirectories(home.resolve("bin"));
        final Path listing = Files.writeString(home.resolve("listing.json"), LISTING);
        final Path porelo =
                Files.writeString(
                        bin.resolve("porelo"),
                        "#!/bin/sh\ncat " + Shell.quote(listing.toString()) + "\n");
        Files.setPosixFilePermissions(porelo, PosixFilePermissions.fromString("rwx------"));
        local = new Local(home, bin);
        this.bin = bin;
        this.listing = listing;
    }

    private Path bin;

    private Path listing;

    // Harm: a real forge adapter left in place names its hosts before the stub's, and the forge
    // note the scenario reads names a real forge host instead of the stub forge's host.
    @Test
    void setsAsideEveryOtherForgeAdapterAndPutsEachBack() throws IOException {
        final ForgeAdaptersAside aside = new ForgeAdaptersAside(local, packaged.toString());

        assertThat(aside.setAside()).containsExactly("forge-a", "forge-b");
        assertThat(names(adapters))
                .as("the stub forge and the adapter that serves no forge stay")
                .containsExactlyInAnyOrder("stub-forge", "transport-c");

        aside.restore();

        assertThat(names(adapters))
                .containsExactlyInAnyOrder("forge-a", "stub-forge", "forge-b", "transport-c");
        assertThat(Files.readString(adapters.resolve("forge-a/adapter"))).isEqualTo("forge-a");
        assertThat(names(adapters.getParent()))
                .as("the folder they were set aside in is gone")
                .containsExactly("adapters");
    }

    // Harm: moving the account's adapter aside does not take away a packaged one of that name, so
    // the scenario would still read the real forge's hosts, and pass or fail by the machine.
    @Test
    void refusesWhileAnotherForgeAdapterIsPackagedAndMovesNothing() throws IOException {
        Files.createDirectories(packaged.resolve("forge-b"));
        final ForgeAdaptersAside aside = new ForgeAdaptersAside(local, packaged.toString());

        assertThatThrownBy(aside::setAside)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("the forge adapter forge-b is packaged");
        assertThat(names(adapters))
                .containsExactlyInAnyOrder("forge-a", "stub-forge", "forge-b", "transport-c");
        assertThat(names(adapters.getParent())).containsExactly("adapters");
    }

    // Harm: an adapter that is listed but not the account's own is one the scenario cannot set
    // aside, and passing over it would leave its hosts in the note.
    @Test
    void refusesAForgeAdapterThatIsNotTheAccountsOwn() throws IOException {
        Files.delete(adapters.resolve("forge-b/adapter"));
        Files.delete(adapters.resolve("forge-b"));
        final ForgeAdaptersAside aside = new ForgeAdaptersAside(local, packaged.toString());

        assertThatThrownBy(aside::setAside)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("forge-b is no directory of the account's own");
        assertThat(names(adapters))
                .containsExactlyInAnyOrder("forge-a", "stub-forge", "transport-c");
    }

    // Harm: an adapter installed again during the scenario would be overwritten by the one set
    // aside, or the one set aside would be moved into it, and the account would lose an adapter.
    @Test
    void refusesToOverwriteAnAdapterInstalledMeanwhileAndKeepsTheOneSetAside() throws IOException {
        final ForgeAdaptersAside aside = new ForgeAdaptersAside(local, packaged.toString());
        aside.setAside();
        Files.createDirectories(adapters.resolve("forge-a"));
        Files.writeString(adapters.resolve("forge-a/adapter"), "installed meanwhile");

        assertThatThrownBy(aside::restore)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("forge-a is there again")
                .hasMessageContaining("put back by hand");

        assertThat(Files.readString(adapters.resolve("forge-a/adapter")))
                .isEqualTo("installed meanwhile");
        assertThat(adapters.resolve("forge-b/adapter")).hasContent("forge-b");
        final List<Path> folders;
        try (Stream<Path> listed = Files.list(adapters.getParent())) {
            folders = listed.filter(one -> !one.equals(adapters)).toList();
        }
        assertThat(folders).hasSize(1);
        assertThat(folders.get(0).resolve("forge-a/adapter")).hasContent("forge-a");
    }

    // Harm: a scenario that never set anything aside must not touch the account after it.
    @Test
    void putsNothingBackWhenNothingWasSetAside() throws IOException {
        new ForgeAdaptersAside(local, packaged.toString()).restore();

        assertThat(names(adapters))
                .containsExactlyInAnyOrder("forge-a", "stub-forge", "forge-b", "transport-c");
    }

    // Harm: setting the stub aside loses the host the scenario asserts, and setting a messaging
    // adapter aside stops what the account's daemon delivers, for no forge host of the note.
    @Test
    void picksOnlyTheForgeAdaptersThatAreNeitherBuiltInNorTheStub() {
        assertThat(ForgeAdaptersAside.others(LISTING)).containsExactly("forge-a", "forge-b");
    }

    // Harm: a leftover folder of an earlier run holds adapters nobody put back; setting more aside
    // beside it would leave two folders, and the earlier one would be forgotten for good.
    @Test
    void refusesWhileAFolderOfAnEarlierRunIsLeft() throws IOException {
        final Path left = Files.createDirectories(adapters.resolveSibling("adapters.aside.Ab12Cd"));
        final ForgeAdaptersAside aside = new ForgeAdaptersAside(local, packaged.toString());

        assertThatThrownBy(aside::setAside)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(left + " is left from an earlier run's set-aside");
        assertThat(names(adapters))
                .containsExactlyInAnyOrder("forge-a", "stub-forge", "forge-b", "transport-c");
        assertThat(names(adapters.getParent()))
                .containsExactlyInAnyOrder("adapters", "adapters.aside.Ab12Cd");
    }

    // Harm: with the adapter directory a link, the folder beside it lies beside the link, maybe on
    // another file system, and what is moved through the link is not where the restore looks.
    @Test
    void refusesWhenTheAdapterDirectoryIsALink() throws IOException {
        final Path real = adapters.resolveSibling("real-adapters");
        Files.move(adapters, real);
        Files.createSymbolicLink(adapters, real);
        final ForgeAdaptersAside aside = new ForgeAdaptersAside(local, packaged.toString());

        assertThatThrownBy(aside::setAside)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("is a symbolic link");
        assertThat(names(real))
                .containsExactlyInAnyOrder("forge-a", "stub-forge", "forge-b", "transport-c");
    }

    // Harm: an adapter that is a link points at a directory the account may not own; moving the
    // link leaves that directory where it was, and nothing says the account's adapter is not its.
    @Test
    void refusesAnAdapterThatIsALink() throws IOException {
        final Path elsewhere = Files.createDirectories(home.resolve("elsewhere/forge-a"));
        Files.writeString(elsewhere.resolve("adapter"), "forge-a");
        Files.delete(adapters.resolve("forge-a/adapter"));
        Files.delete(adapters.resolve("forge-a"));
        Files.createSymbolicLink(adapters.resolve("forge-a"), elsewhere);
        final ForgeAdaptersAside aside = new ForgeAdaptersAside(local, packaged.toString());

        assertThatThrownBy(aside::setAside)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("forge-a is no directory of the account's own");
        assertThat(Files.isSymbolicLink(adapters.resolve("forge-a"))).isTrue();
        assertThat(names(adapters.getParent())).containsExactly("adapters");
    }

    // Harm: a move that fails half way left the adapters that did move in a folder the kit no
    // longer knew, so the scenario's end put none of them back.
    @Test
    void putsBackWhatMovedWhenAMoveFailsHalfWay() throws IOException {
        final Path mv =
                Files.writeString(
                        bin.resolve("mv"),
                        "#!/bin/sh\ncase \"$*\" in */forge-b*) echo \"mv refused on purpose\" >&2;"
                                + " exit 1 ;; esac\nexec /usr/bin/mv \"$@\"\n");
        Files.setPosixFilePermissions(mv, PosixFilePermissions.fromString("rwx------"));
        final ForgeAdaptersAside aside = new ForgeAdaptersAside(local, packaged.toString());

        assertThatThrownBy(aside::setAside)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("what moved is in")
                .hasMessageContaining("mv refused on purpose");
        assertThat(names(adapters))
                .containsExactlyInAnyOrder("stub-forge", "forge-b", "transport-c");

        aside.restore();

        assertThat(names(adapters))
                .containsExactlyInAnyOrder("forge-a", "stub-forge", "forge-b", "transport-c");
        assertThat(names(adapters.getParent())).containsExactly("adapters");
    }

    // Harm: a folder that vanished took the adapters with it; a restore that said nothing would
    // leave the account without them unnoticed.
    @Test
    void failsLoudWhenTheFolderIsGone() throws IOException {
        final ForgeAdaptersAside aside = new ForgeAdaptersAside(local, packaged.toString());
        aside.setAside();
        final Path folder = folder();
        for (final String name : List.of("forge-a", "forge-b")) {
            Files.move(folder.resolve(name), adapters.resolve(name));
        }
        Files.delete(folder);

        assertThatThrownBy(aside::restore)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(folder + " the forge adapters were set aside in is gone");
        assertThatThrownBy(aside::restore)
                .as("the folder is still known after a failed restore")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("is gone");
    }

    // Harm: a machine that could not be reached at the restore made the kit forget the folder, so
    // a later restore had nothing to put back, and nobody was told where the adapters were.
    @Test
    void keepsTheFolderWhenTheMachineCannotBeReached() throws IOException {
        final ForgeAdaptersAside aside = new ForgeAdaptersAside(local, packaged.toString());
        aside.setAside();
        final Path folder = folder();
        local.unreachable = true;

        assertThatThrownBy(aside::restore)
                .isInstanceOf(IOException.class)
                .hasMessageContaining(folder.toString())
                .hasMessageContaining("put back by hand");

        local.unreachable = false;
        aside.restore();
        assertThat(names(adapters))
                .containsExactlyInAnyOrder("forge-a", "stub-forge", "forge-b", "transport-c");
    }

    // Harm: a folder line the kit cannot find leaves moved adapters in a folder it never restores.
    @Test
    void refusesASetAsideThatNamesNoFolder() throws IOException {
        local.dropMarker = true;
        final ForgeAdaptersAside aside = new ForgeAdaptersAside(local, packaged.toString());

        assertThatThrownBy(aside::setAside)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("named no folder");
    }

    // Harm: a name the kit did not check reaches the shell and could name any path in the account.
    @Test
    void neverMovesAnAdapterListedByNoValidName() throws IOException {
        Files.createDirectories(adapters.resolve("Bad_Name"));
        Files.writeString(
                listing,
                """
                {"adapters":[
                 {"adapter":"forge-a","builtIn":false,"description":{"adapter":"forge-a","services":[{"name":"review"}]}},
                 {"adapter":"Bad_Name","builtIn":false,"description":{"adapter":"Bad_Name","services":[{"name":"review"}]}}
                ]}
                """);
        final ForgeAdaptersAside aside = new ForgeAdaptersAside(local, packaged.toString());

        assertThatThrownBy(aside::setAside)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("named an adapter Bad_Name");
        assertThat(names(adapters))
                .containsExactlyInAnyOrder(
                        "forge-a", "stub-forge", "forge-b", "transport-c", "Bad_Name");
        assertThat(names(adapters.getParent())).containsExactly("adapters");
    }

    // Harm: Porelo takes a relative XDG_DATA_HOME as unset; the kit moving adapters under it would
    // leave the ones Porelo reads in place.
    @Test
    void takesARelativeDataHomeAsUnsetAsPoreloDoes() throws IOException {
        final Path standard = home.resolve(".local/share/porelo/adapters");
        Files.createDirectories(standard.getParent());
        Files.move(adapters, standard);
        local.dataHome = "data";
        final ForgeAdaptersAside aside = new ForgeAdaptersAside(local, packaged.toString());

        assertThat(aside.setAside()).containsExactly("forge-a", "forge-b");
        assertThat(names(standard)).containsExactlyInAnyOrder("stub-forge", "transport-c");

        aside.restore();
        assertThat(names(standard))
                .containsExactlyInAnyOrder("forge-a", "stub-forge", "forge-b", "transport-c");
    }

    private Path folder() throws IOException {
        try (Stream<Path> listed = Files.list(adapters.getParent())) {
            return listed.filter(one -> one.getFileName().toString().startsWith("adapters.aside."))
                    .findFirst()
                    .orElseThrow();
        }
    }

    private static List<String> names(Path directory) throws IOException {
        try (Stream<Path> listed = Files.list(directory)) {
            return listed.map(one -> one.getFileName().toString()).toList();
        }
    }

    /**
     * Runs the commands here, in the test's home, with its {@code porelo} first on the path, and a
     * banner line before what each command but the listing prints, as a machine's shell may print
     * one.
     */
    private static final class Local implements ForgeStub.Script {

        private final Path home;

        private final Path bin;

        /** What {@code XDG_DATA_HOME} is set to. */
        String dataHome;

        /** Whether the marker lines are taken out of what a command printed. */
        boolean dropMarker;

        /** Whether the machine cannot be reached. */
        boolean unreachable;

        Local(Path home, Path bin) {
            this.home = home;
            this.bin = bin;
            this.dataHome = home.resolve("data").toString();
        }

        @Override
        public Ssh.Output run(final String command) throws IOException {
            return run(command, "");
        }

        @Override
        public Ssh.Output run(final String command, final String stdin) throws IOException {
            if (unreachable) {
                throw new IOException("the machine cannot be reached");
            }
            final ProcessBuilder builder = new ProcessBuilder("bash", "-c", command);
            final Map<String, String> environment = builder.environment();
            environment.put("HOME", home.toString());
            environment.put("XDG_DATA_HOME", dataHome);
            environment.put("PATH", bin + ":/usr/bin:/bin");
            final Process process = builder.start();
            try (OutputStream in = process.getOutputStream()) {
                in.write(stdin.getBytes(StandardCharsets.UTF_8));
            }
            final String printed =
                    new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            final String out =
                    (command.startsWith("porelo ") ? "" : "Welcome to the test machine\n")
                            + (dropMarker
                                    ? printed.replaceAll(
                                            "(?m)^" + ForgeAdaptersAside.MARKER + ".*\n?", "")
                                    : printed);
            final String err =
                    new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            try {
                return new Ssh.Output(out, err, process.waitFor());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", ex);
            }
        }
    }
}
