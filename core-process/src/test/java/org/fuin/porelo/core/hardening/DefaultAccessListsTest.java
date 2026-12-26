package org.fuin.porelo.core.hardening;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Harm: a list on the folder above makes what Porelo keeps private readable by everybody. */
class DefaultAccessListsTest {

    @TempDir Path dir;

    private Path home;

    private Path own;

    @BeforeEach
    void aHomeWhoseListOpensEverythingNew() throws Exception {
        home = Files.createDirectory(dir.resolve("home"));
        own = home.resolve(".config/porelo");
        run("setfacl", "-d", "-m", "u::rwx,g::rx,o::rx", home.toString());
        assertThat(DefaultAccessLists.on(home)).as("the list setfacl put there").isTrue();
    }

    @Test
    void aMissingFolderIsMadeWithoutTheListAndWhatIsMadeInItIsTheOwnersAlone() throws Exception {
        DefaultAccessLists.removeFrom(List.of(own));

        assertThat(mode(own)).as("the folder").isEqualTo("rwx------");
        run("sh", "-c", "umask 077 && git init -q --bare \"$0\"", own + "/mirror");
        assertThat(mode(own.resolve("mirror"))).as("a folder git made").isEqualTo("rwx------");
        assertThat(mode(own.resolve("mirror/config"))).as("git's file").isEqualTo("rw-------");
    }

    @Test
    void aStandingFolderLosesTheListItWasHanded() throws Exception {
        Files.createDirectories(own);
        assertThat(DefaultAccessLists.on(own)).as("the list was handed on").isTrue();

        DefaultAccessLists.removeFrom(List.of(own));

        assertThat(DefaultAccessLists.on(own)).as("the list afterwards").isFalse();
    }

    @Test
    void oneThatLiesInAnotherLeavesTheOuterToTheOwnerAlone() throws Exception {
        DefaultAccessLists.removeFrom(List.of(own.resolve("deeper/config"), own));

        assertThat(mode(own)).as("the outer folder").isEqualTo("rwx------");
        assertThat(own).as("no list there that the inner one could get").isEmptyDirectory();
    }

    @Test
    void theFoldersAboveKeepTheirs() throws Exception {
        DefaultAccessLists.removeFrom(List.of(own));

        assertThat(DefaultAccessLists.on(home)).as("the home's list").isTrue();
        assertThat(DefaultAccessLists.on(home.resolve(".config"))).as(".config's list").isTrue();
    }

    @Test
    void withoutAListAboveNothingIsMade() throws Exception {
        final Path plain = Files.createDirectory(dir.resolve("plain"));

        DefaultAccessLists.removeFrom(List.of(plain.resolve("a/porelo")));

        assertThat(plain).as("a home without a list").isEmptyDirectory();
    }

    @Test
    void aFolderReachedByALinkLosesItsList() throws Exception {
        final Path elsewhere = Files.createDirectory(home.resolve("elsewhere"));
        final Path link = Files.createSymbolicLink(home.resolve("link"), elsewhere);

        DefaultAccessLists.removeFrom(List.of(link));

        assertThat(DefaultAccessLists.on(elsewhere)).as("the folder's own list").isFalse();
    }

    @Test
    void aFileSystemWithoutListsAndAMissingFolderHaveNone() throws Exception {
        final Path without = Path.of("/proc/self");
        assertThat(DefaultAccessLists.on(without)).as("a folder of proc").isFalse();
        DefaultAccessLists.remove(without);

        assertThat(DefaultAccessLists.on(dir.resolve("gone"))).as("a missing folder").isFalse();
        DefaultAccessLists.remove(dir.resolve("gone"));
    }

    private static String mode(final Path path) throws Exception {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(path));
    }

    private static void run(final String... command) throws Exception {
        final Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        final String said =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(said).isTrue();
        assertThat(process.exitValue()).as(said).isZero();
    }
}
