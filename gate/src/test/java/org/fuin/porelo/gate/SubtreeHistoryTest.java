package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Subtrees are read from what {@code git subtree} itself leaves in a history, so the histories here
 * are made by it, and by commits that only pretend.
 */
class SubtreeHistoryTest {

    private static final Map<String, String> IDENTITY =
            Map.of(
                    "GIT_CONFIG_GLOBAL", "/dev/null",
                    "GIT_AUTHOR_NAME", "T",
                    "GIT_AUTHOR_EMAIL", "t@example.org",
                    "GIT_COMMITTER_NAME", "T",
                    "GIT_COMMITTER_EMAIL", "t@example.org");

    @TempDir Path dir;

    private final CommandRunner runner = new ProcessCommandRunner();

    private Path checkout;

    private Path one;

    private Path two;

    @BeforeEach
    void repositories() throws IOException {
        one = repository("one", "LIBRARY");
        two = repository("two", "MANUAL");
        checkout = repository("checkout", "README");
        for (final Path source : List.of(one, two)) {
            git(checkout, "remote", "add", source.getFileName().toString(), source.toString());
        }
        git(checkout, "fetch", "-q", "--all");
    }

    @Test
    void twoSquashedSubtreesAreFoundWithTheRemotesThatHoldThem() {
        add("lib", "one", true);
        add("docs", "two", true);

        final SubtreeHistory.Reading reading = read();

        assertThat(reading.commit()).isEqualTo(head(checkout));
        assertThat(reading.subtrees())
                .extracting(
                        SubtreeHistory.Found::directory,
                        SubtreeHistory.Found::split,
                        SubtreeHistory.Found::squashed,
                        SubtreeHistory.Found::remotes)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                "docs", head(two), true, List.of(remote("two", two))),
                        org.assertj.core.groups.Tuple.tuple(
                                "lib", head(one), true, List.of(remote("one", one))));
        assertThat(reading.unproven()).isEmpty();
        assertThat(reading.submodules()).isEmpty();
        assertThat(reading.shallow()).isFalse();
    }

    @Test
    void aRepositoryWithoutSubtreesNamesNone() {
        assertThat(read().subtrees()).isEmpty();
        assertThat(read().unproven()).isEmpty();
    }

    @Test
    void aRepositoryWithoutACommitNamesNone() {
        final Path empty = dir.resolve("empty");
        git(dir, "init", "-q", empty.toString());

        assertThat(new SubtreeHistory(runner, empty).read("HEAD").commit()).isEmpty();
    }

    @Test
    void aSubtreeAddedWithItsHistoryIsNotSquashed() {
        add("lib", "one", false);

        assertThat(read().subtrees())
                .singleElement()
                .satisfies(
                        found -> {
                            assertThat(found.split()).isEqualTo(head(one));
                            assertThat(found.squashed()).isFalse();
                        });
    }

    @Test
    void aHistoryMergedIntoASquashedSubtreeLaterIsSeenThoughNoLineNamesIt() throws IOException {
        add("lib", "one", true);
        commit(one, "NEWS", "more");
        git(checkout, "fetch", "-q", "one");
        git(
                checkout,
                "merge",
                "-q",
                "-s",
                "ours",
                "--no-edit",
                "--allow-unrelated-histories",
                "one/main");

        assertThat(read().subtrees())
                .singleElement()
                .extracting(SubtreeHistory.Found::squashed)
                .isEqualTo(false);
    }

    @Test
    void aPulledSubtreeStandsAtTheCommitPulledLast() throws IOException {
        add("lib", "one", true);
        commit(one, "NEWS", "more");
        git(checkout, "fetch", "-q", "one");
        git(checkout, "subtree", "-q", "merge", "--squash", "--prefix=lib", "one/main");

        assertThat(read().subtrees())
                .singleElement()
                .satisfies(
                        found -> {
                            assertThat(found.split()).isEqualTo(head(one));
                            assertThat(found.squashed()).isTrue();
                        });
    }

    @Test
    void aCommitThatOnlySaysTheLinesMakesNoSource() {
        git(
                checkout,
                "commit",
                "-q",
                "--allow-empty",
                "-m",
                "Improve the README",
                "-m",
                lines("src", head(one)));
        mkdirCommit("src");

        final SubtreeHistory.Reading reading = read();

        assertThat(reading.subtrees()).isEmpty();
        assertThat(reading.unproven()).containsExactly("src");
    }

    @Test
    void aForgedSquashWhoseTreeIsNotTheSourcesMakesNoSource() {
        mkdirCommit("src");
        git(
                checkout,
                "commit",
                "-q",
                "--allow-empty",
                "-m",
                "Squashed 'src/' content from commit 1234567",
                "-m",
                lines("src", head(one)));

        assertThat(read().subtrees()).isEmpty();
        assertThat(read().unproven()).containsExactly("src");
    }

    @Test
    void aForgedSquashThatStandsOnWorkMakesNoSourceThoughItsCommitIsUnknown() {
        mkdirCommit("src");
        git(
                checkout,
                "commit",
                "-q",
                "--allow-empty",
                "-m",
                "Squashed 'src/' content from commit 1234567",
                "-m",
                lines("src", "1".repeat(40)));

        assertThat(read().subtrees()).isEmpty();
        assertThat(read().unproven()).containsExactly("src");
    }

    @Test
    void aMergeThatNamesAnotherCommitThanItJoinedMakesNoSource() {
        mkdirCommit("src");
        git(
                checkout,
                "merge",
                "-q",
                "--no-ff",
                "--allow-unrelated-histories",
                "-s",
                "ours",
                "-m",
                "Add 'src/'",
                "-m",
                lines("src", "1".repeat(40)) + "\ngit-subtree-mainline: " + head(checkout),
                "one/main");

        assertThat(read().subtrees()).isEmpty();
        assertThat(read().unproven()).containsExactly("src");
    }

    @Test
    void aRepositoryThatCannotBeReadIsNoRepositoryWithoutSubtrees() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new SubtreeHistory(runner, dir.resolve("none")).read("HEAD"))
                .isInstanceOf(org.fuin.porelo.core.process.CommandException.class);
    }

    @Test
    void aDirectoryRemovedSinceIsNoSourceAndNoFault() {
        add("lib", "one", true);
        git(checkout, "rm", "-q", "-r", "lib");
        git(checkout, "commit", "-q", "-m", "Remove the library");

        assertThat(read().subtrees()).isEmpty();
        assertThat(read().unproven()).isEmpty();
    }

    @Test
    void anAddressNoRemoteHoldsIsNotKnown() {
        add("lib", "one", true);
        git(checkout, "remote", "remove", "one");

        assertThat(read().subtrees())
                .singleElement()
                .extracting(SubtreeHistory.Found::remotes)
                .isEqualTo(List.of());
    }

    @Test
    void everyRemoteThatHoldsTheCommitIsNamed() {
        final Path fork = dir.resolve("fork");
        git(dir, "clone", "-q", one.toString(), fork.toString());
        git(checkout, "remote", "add", "a/fork", fork.toString());
        git(checkout, "fetch", "-q", "a/fork");
        add("lib", "one", true);

        assertThat(read().subtrees().getFirst().remotes())
                .containsExactly(remote("a/fork", fork), remote("one", one));
    }

    @Test
    void aRemotesCredentialIsNotHandedOn() {
        add("lib", "one", true);
        git(
                checkout,
                "remote",
                "set-url",
                "one",
                "https://bob:marker-secret@forge.example/acme/lib.git");

        assertThat(read().subtrees().getFirst().remotes())
                .containsExactly(
                        new SubtreeHistory.Remote(
                                "one", "https://forge.example/acme/lib.git", "main"));
    }

    // Harm: the listing shows, and a yes keeps, a password no rule can cut out of the address.
    @Test
    void aRemoteWhosePasswordCannotBeToldApartIsLeftOut() {
        add("lib", "one", true);
        final String unclear = "https://bob:pa/marker-secret@forge.example/acme/lib.git";
        git(checkout, "remote", "set-url", "one", unclear);
        git(checkout, "remote", "add", "origin", unclear);

        assertThat(read().subtrees().getFirst().remotes()).isEmpty();
        assertThat(new SubtreeHistory(runner, checkout).origin()).isEmpty();

        // git's own rewriting makes a path of it, which reads as an address without a password.
        git(checkout, "config", "url./srv/git/.insteadOf", "https://");
        assertThat(read().subtrees().getFirst().remotes()).isEmpty();
        assertThat(new SubtreeHistory(runner, checkout).origin()).isEmpty();
    }

    @Test
    void ofSeveralBranchesTheRemotesDefaultIsMeantAndElseNone() {
        git(one, "branch", "stable");
        git(checkout, "fetch", "-q", "one");
        add("lib", "one", true);
        // A newer git notes the remote's default when it fetches.
        git(checkout, "remote", "set-head", "one", "--delete");

        assertThat(read().subtrees().getFirst().remotes().getFirst().branch()).isNull();

        git(checkout, "remote", "set-head", "one", "stable");

        assertThat(read().subtrees().getFirst().remotes().getFirst().branch()).isEqualTo("stable");
    }

    @Test
    void aSubmoduleIsNamedByItsPath() {
        git(
                checkout,
                "-c",
                "protocol.file.allow=always",
                "submodule",
                "--quiet",
                "add",
                one.toString(),
                "vendored/größe");
        git(checkout, "commit", "-q", "-m", "a submodule");

        assertThat(read().submodules()).containsExactly("vendored/größe");
    }

    @Test
    void aCutHistoryIsSaid() {
        add("lib", "one", true);
        final Path cut = dir.resolve("cut");
        git(dir, "clone", "-q", "--depth=1", "file://" + checkout, cut.toString());

        assertThat(new SubtreeHistory(runner, cut).read("HEAD").shallow()).isTrue();
    }

    @Test
    void onlyTheHistoryOfTheAskedBranchCounts() {
        git(checkout, "branch", "before");
        add("lib", "one", true);

        assertThat(new SubtreeHistory(runner, checkout).read("refs/heads/before").subtrees())
                .isEmpty();
    }

    @Test
    void thePersonsOwnGitSettingsChangeNothing() {
        add("lib", "one", true);
        git(checkout, "config", "grep.patternType", "fixed");
        git(checkout, "config", "log.showSignature", "true");
        git(checkout, "config", "color.ui", "always");

        assertThat(read().subtrees()).hasSize(1);
    }

    private SubtreeHistory.Reading read() {
        return new SubtreeHistory(runner, checkout).read("HEAD");
    }

    private static SubtreeHistory.Remote remote(final String name, final Path address) {
        return new SubtreeHistory.Remote(name, address.toString(), "main");
    }

    private static String lines(final String directory, final String split) {
        return "git-subtree-dir: " + directory + "\ngit-subtree-split: " + split;
    }

    private void add(final String directory, final String remote, final boolean squash) {
        final List<String> all =
                new ArrayList<>(List.of("subtree", "-q", "add", "--prefix=" + directory));
        if (squash) {
            all.add("--squash");
        }
        all.add("refs/remotes/" + remote + "/main");
        git(checkout, all.toArray(String[]::new));
    }

    private void mkdirCommit(final String directory) {
        try {
            Files.createDirectories(checkout.resolve(directory));
            commit(checkout, directory + "/private.txt", "private");
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private Path repository(final String name, final String file) throws IOException {
        final Path made = dir.resolve(name);
        git(dir, "init", "-q", "-b", "main", made.toString());
        commit(made, file, file);
        return made;
    }

    private void commit(final Path repository, final String file, final String content)
            throws IOException {
        Files.writeString(repository.resolve(file), content);
        git(repository, "add", "--", file);
        git(repository, "commit", "-q", "-m", "Add " + file);
    }

    private String head(final Path repository) {
        return git(repository, "rev-parse", "HEAD").strip();
    }

    private String git(final Path where, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        return runner.runOrFail(Command.of(all).in(where).withEnvironment(IDENTITY))
                .standardOutput();
    }
}
