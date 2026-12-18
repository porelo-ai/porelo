package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A pull with real git on a checkout {@code git subtree} made: the files arrive and the source's
 * words do not, and a pull that fails leaves the checkout as it was.
 */
class SubtreePullTest {

    private static final Map<String, String> ALONE =
            Map.of(
                    "GIT_CONFIG_GLOBAL", "/dev/null",
                    "GIT_CONFIG_NOSYSTEM", "1",
                    "EMAIL", "");

    private static final String SAID = "secret-customer-subject";

    @TempDir Path dir;

    private final CommandRunner real =
            command -> new ProcessCommandRunner().run(command.withEnvironment(ALONE));

    private final List<Command> ran = new CopyOnWriteArrayList<>();

    private final CommandRunner runner =
            command -> {
                ran.add(command);
                return real.run(command);
            };

    private Path source;

    private Path checkout;

    @BeforeEach
    void aCheckoutWithASubtree() throws IOException {
        source = repository("source", "Source Person", "source-person@example.org");
        commit(source, "FILE", "one\n", "old-subject");
        checkout = repository("checkout", "The Person", "person@example.org");
        commit(checkout, "README", "app\n", "first");
        git(checkout, "subtree", "add", "-q", "--squash", "--prefix=vendor/lib", at(), "main");
    }

    @Test
    void theFilesArriveAndTheSourcesCommitsDoNot() throws IOException {
        commit(source, "FILE", "two\n", SAID);
        commit(source, "deep/NEW", "new\n", SAID);

        final SubtreePull.Result pulled = pull();

        assertThat(pulled.state()).as(pulled.detail()).isEqualTo(SubtreePull.State.PULLED);
        assertThat(pulled.commit()).isEqualTo(head(checkout));
        assertThat(checkout.resolve("vendor/lib/FILE")).hasContent("two\n");
        assertThat(checkout.resolve("vendor/lib/deep/NEW")).hasContent("new\n");
        assertThat(checkout.resolve("README")).hasContent("app\n");
        assertThat(git(checkout, "status", "--porcelain")).isEmpty();
        assertThat(git(checkout, "log", "-2", "--format=%an <%ae>").lines())
                .as("the person's own commits")
                .containsOnly("The Person <person@example.org>");

        final String objects =
                git(checkout, "cat-file", "--batch-all-objects", "--unordered", "--batch");
        assertThat(objects)
                .as("git subtree add brought the first commit, so a subject would be found")
                .contains("old-subject");
        for (final String place :
                List.of(
                        objects,
                        git(checkout, "log", "--all", "--format=%B%an%ae"),
                        git(checkout, "reflog", "--all"))) {
            assertThat(place).doesNotContain(SAID);
        }
        assertThat(git(checkout, "log", "--all", "--format=%an%ae"))
                .doesNotContain("source-person");
        assertThat(git(checkout, "log", "-1", "--format=%B", "HEAD^2"))
                .contains("git-subtree-dir: vendor/lib", "git-subtree-split: " + head(source));
    }

    @Test
    void nothingOfTheAddressStaysInTheCheckout() throws IOException {
        Files.deleteIfExists(checkout.resolve(".git/FETCH_HEAD"));
        commit(source, "FILE", "two\n", "next");

        assertThat(pull().state()).isEqualTo(SubtreePull.State.PULLED);

        assertThat(checkout.resolve(".git/FETCH_HEAD")).doesNotExist();
        assertThat(git(checkout, "config", "--local", "--list")).doesNotContain(at());
        assertThat(git(checkout, "for-each-ref", "--format=%(refname)").strip())
                .isEqualTo("refs/heads/main");
    }

    @Test
    void theHistoryReadsAsSquashedAtTheNewCommitAndGitSubtreeWorksOnIt() throws IOException {
        commit(source, "FILE", "two\n", "second");
        assertThat(pull().state()).isEqualTo(SubtreePull.State.PULLED);

        assertThat(new SubtreeHistory(real, checkout).read("HEAD").subtrees())
                .singleElement()
                .satisfies(
                        found -> {
                            assertThat(found.directory()).isEqualTo("vendor/lib");
                            assertThat(found.split()).isEqualTo(head(source));
                            assertThat(found.squashed()).isTrue();
                        });

        commit(source, "FILE", "three\n", "third");
        git(checkout, "subtree", "pull", "-q", "--squash", "--prefix=vendor/lib", at(), "main");
        assertThat(checkout.resolve("vendor/lib/FILE")).hasContent("three\n");

        commit(checkout, "vendor/lib/MINE", "mine\n", "mine");
        final String split = git(checkout, "subtree", "split", "-q", "--prefix=vendor/lib").strip();
        assertThat(git(checkout, "rev-parse", split + "^").strip())
                .as("the person's commit stands on the source's own")
                .isEqualTo(head(source));
    }

    @Test
    void aSecondPullFollowsTheFirstAndKeepsThePersonsOwnChange() throws IOException {
        commit(checkout, "vendor/lib/MINE", "mine\n", "mine");
        commit(source, "FILE", "two\n", "second");
        assertThat(pull().state()).isEqualTo(SubtreePull.State.PULLED);
        commit(source, "FILE", "three\n", "third");
        assertThat(pull().state()).isEqualTo(SubtreePull.State.PULLED);

        assertThat(checkout.resolve("vendor/lib/FILE")).hasContent("three\n");
        assertThat(checkout.resolve("vendor/lib/MINE")).hasContent("mine\n");
    }

    @Test
    void aSourceThatDidNotMoveIsNotFetched() throws IOException {
        final Map<String, String> before = snapshot();

        assertThat(pull().state()).isEqualTo(SubtreePull.State.UNCHANGED);

        assertThat(snapshot()).isEqualTo(before);
        assertThat(ran).noneMatch(command -> command.arguments().contains("fetch"));
        assertThat(ran).anyMatch(command -> command.arguments().contains("ls-remote"));
    }

    @Test
    void aConflictLeavesTheCheckoutAsItWas() throws IOException {
        commit(checkout, "vendor/lib/FILE", "mine\n", "mine");
        Files.writeString(checkout.resolve("untracked"), "kept\n");
        commit(source, "FILE", "two\n", SAID);
        final Map<String, String> before = snapshot();

        final SubtreePull.Result failed = pull();

        assertThat(failed.state()).isEqualTo(SubtreePull.State.FAILED);
        assertThat(failed.detail())
                .contains("vendor/lib/FILE", "by hand")
                .doesNotContain("could not be put back");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void aHookThatRefusesLeavesTheCheckoutAsItWas() throws IOException {
        commit(source, "FILE", "two\n", "second");
        for (final String hook : List.of("pre-merge-commit", "commit-msg")) {
            final Path file = hook(checkout.resolve(".git/hooks"), hook, "exit 1");
            final Map<String, String> before = snapshot();

            final SubtreePull.Result failed = pull();

            assertThat(failed.state()).as(hook).isEqualTo(SubtreePull.State.FAILED);
            assertThat(failed.detail()).contains("hook").doesNotContain("could not be put back");
            assertThat(snapshot()).as(hook).isEqualTo(before);
            Files.delete(file);
        }
        assertThat(pull().state())
                .as("nothing else refused it")
                .isEqualTo(SubtreePull.State.PULLED);
    }

    @Test
    void aHookThatFailsAfterTheCommitDoesNotHideThePull() throws IOException {
        commit(source, "FILE", "two\n", "second");
        hook(checkout.resolve(".git/hooks"), "post-merge", "exit 1");

        assertThat(pull().state()).isEqualTo(SubtreePull.State.PULLED);
    }

    @Test
    void aHookTheSourceBringsIsNotRun() throws IOException {
        final Path marker = dir.resolve("ran");
        final Path hooks = checkout.resolve("vendor/lib/hooks");
        git(checkout, "config", "core.hooksPath", "vendor/lib/hooks");
        hook(source.resolve("hooks"), "pre-merge-commit", "echo ran > '" + marker + "'");
        git(source, "add", "-A");
        git(source, "commit", "-q", "-m", "hooks");
        Files.createDirectories(hooks);
        final Map<String, String> before = snapshot();

        final SubtreePull.Result failed = pull();

        assertThat(failed.state()).isEqualTo(SubtreePull.State.FAILED);
        assertThat(failed.detail()).contains("core.hooksPath");
        assertThat(marker).doesNotExist();
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void aHookLinkedIntoTheDirectoryIsTheSourcesToo() throws IOException {
        commit(checkout, "vendor/lib/check.sh", "#!/bin/sh\n", "mine");
        Files.createDirectories(checkout.resolve(".git/hooks"));
        Files.createSymbolicLink(
                checkout.resolve(".git/hooks/post-merge"), checkout.resolve("vendor/lib/check.sh"));
        commit(source, "FILE", "two\n", "second");

        assertThat(pull().detail()).contains("core.hooksPath");
    }

    @Test
    void aFilterTheSourcesAttributesNameDoesNotWriteItsFiles() throws IOException {
        final Path marker = dir.resolve("filtered");
        git(checkout, "config", "filter.My.Own.smudge", "echo ran > '" + marker + "'; cat");
        git(checkout, "config", "filter.My.Own.clean", "cat");
        git(checkout, "config", "filter.My.Own.required", "true");
        commit(source, ".gitattributes", "* filter=My.Own\n", "attributes");
        commit(source, "FILE", "two\n", "second");

        final SubtreePull.Result pulled = pull();

        assertThat(pulled.state()).as(pulled.detail()).isEqualTo(SubtreePull.State.PULLED);
        assertThat(marker).doesNotExist();
        assertThat(checkout.resolve("vendor/lib/FILE")).hasContent("two\n");

        // The control: the same filter does write a file where nothing turns it off.
        Files.delete(checkout.resolve("vendor/lib/FILE"));
        git(checkout, "checkout", "--", "vendor/lib/FILE");
        assertThat(marker).exists();
    }

    @Test
    void aSourceThatNowHoldsASubmoduleIsRefusedBeforeTheCheckoutIsTouched() throws IOException {
        final Map<String, String> before = snapshot();
        git(source, "update-index", "--add", "--cacheinfo", "160000," + head(source) + ",sub");
        git(source, "commit", "-q", "-m", "pointer");
        assertSubmodule(before);
        git(source, "rm", "-q", "--cached", "sub");
        commit(source, "deep/.gitmodules", "", "settings");
        assertSubmodule(before);
        git(source, "rm", "-q", "deep/.gitmodules");
        commit(source, "f\u00fcr \"uns\"/.gitmodules", "", "in a directory git quotes");
        assertSubmodule(before);
    }

    private void assertSubmodule(final Map<String, String> before) throws IOException {
        final SubtreePull.Result failed = pull();
        assertThat(failed.state()).isEqualTo(SubtreePull.State.FAILED);
        assertThat(failed.detail()).contains("now holds a submodule");
        assertThat(snapshot()).isEqualTo(before);
        assertThat(ran).noneMatch(command -> command.arguments().contains("merge"));
    }

    @Test
    void aMergeOfThePersonsOwnIsNeverAborted() throws IOException {
        git(checkout, "checkout", "-q", "-b", "side");
        commit(checkout, "SIDE", "side\n", "side");
        git(checkout, "checkout", "-q", "main");
        git(checkout, "merge", "-q", "--no-ff", "--no-commit", "side");
        commit(source, "FILE", "two\n", "second");
        final Map<String, String> before = snapshot();

        final SubtreePull.Result failed = pull();

        assertThat(failed.state()).isEqualTo(SubtreePull.State.FAILED);
        assertThat(failed.detail()).contains("under way", "MERGE_HEAD");
        assertThat(checkout.resolve(".git/MERGE_HEAD")).exists();
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void anUntrackedFileInTheWayIsKept() throws IOException {
        Files.writeString(checkout.resolve("vendor/lib/NEW"), "the person's\n");
        commit(source, "NEW", "the source's\n", "new");
        final Map<String, String> before = snapshot();

        assertThat(pull().state()).isEqualTo(SubtreePull.State.FAILED);

        assertThat(snapshot()).isEqualTo(before);
        assertThat(checkout.resolve("vendor/lib/NEW")).hasContent("the person's\n");
    }

    @Test
    void anIgnoredFileOfThePersonsIsNeverWrittenOver() throws IOException {
        commit(checkout, ".gitignore", "secret*\n", "ignore");
        Files.writeString(checkout.resolve("vendor/lib/secret.env"), "mine\n");
        Files.writeString(checkout.resolve("vendor/lib/secret-folder"), "mine\n");
        commit(source, "secret.env", "theirs\n", "next");
        commit(source, "secret-folder/file", "theirs\n", "folder");
        final String before = head(checkout);

        final SubtreePull.Result refused = pull();

        assertThat(refused.state()).isEqualTo(SubtreePull.State.FAILED);
        assertThat(refused.detail()).contains("vendor/lib/secret.env", "vendor/lib/secret-folder");
        assertThat(checkout.resolve("vendor/lib/secret.env")).hasContent("mine\n");
        assertThat(checkout.resolve("vendor/lib/secret-folder")).hasContent("mine\n");
        assertThat(head(checkout)).isEqualTo(before);

        Files.delete(checkout.resolve("vendor/lib/secret.env"));
        Files.delete(checkout.resolve("vendor/lib/secret-folder"));
        Files.writeString(checkout.resolve("vendor/lib/secret-other"), "mine\n");
        assertThat(pull().state()).isEqualTo(SubtreePull.State.PULLED);
        assertThat(checkout.resolve("vendor/lib/secret-other")).hasContent("mine\n");
    }

    @Test
    void aCommitThePersonMakesDuringTheFetchIsPulledOnto() throws IOException {
        commit(source, "FILE", "two\n", "second");
        final java.util.concurrent.atomic.AtomicBoolean once =
                new java.util.concurrent.atomic.AtomicBoolean();
        final SubtreePull busy =
                new SubtreePull(
                        runner,
                        new SourceRemote(
                                command -> {
                                    if (command.arguments().contains("fetch")
                                            && once.compareAndSet(false, true)) {
                                        try {
                                            commit(checkout, "README", "later\n", "meanwhile");
                                        } catch (final IOException ex) {
                                            throw new java.io.UncheckedIOException(ex);
                                        }
                                    }
                                    return real.run(command);
                                },
                                url -> GitCredentials.Lease.EMPTY,
                                java.util.function.UnaryOperator.identity(),
                                Duration.ofSeconds(30)),
                        checkout,
                        Duration.ofSeconds(60));

        final SubtreePull.Result pulled = busy.pull("vendor/lib", at(), "main");

        assertThat(once).isTrue();
        assertThat(pulled.state()).as(pulled.detail()).isEqualTo(SubtreePull.State.PULLED);
        assertThat(checkout.resolve("README")).hasContent("later\n");
        assertThat(checkout.resolve("vendor/lib/FILE")).hasContent("two\n");
    }

    @Test
    void aCheckoutWithoutAnIdentityIsSaidSo() throws IOException {
        commit(source, "FILE", "two\n", "second");
        git(checkout, "config", "--unset", "user.name");
        git(checkout, "config", "--unset", "user.email");
        git(checkout, "config", "user.useConfigOnly", "true");

        assertThat(pull().detail()).contains("user.name");
    }

    @Test
    void aSourceThatCannotBeReadOrHasNoSuchBranchIsSaidSo() {
        final SubtreePull.Result unread =
                puller().pull("vendor/lib", dir.resolve("none").toString(), "main");

        assertThat(unread.state()).isEqualTo(SubtreePull.State.FAILED);
        assertThat(unread.unread()).isNotNull();
        assertThat(unread.detail()).isEmpty();
        assertThat(puller().pull("vendor/lib", at(), "gone").detail()).contains("no branch 'gone'");
    }

    @Test
    void aSubtreeWithItsWholeHistoryIsNotPulled() throws IOException {
        git(checkout, "subtree", "add", "-q", "--prefix=whole", at(), "main");
        commit(source, "FILE", "two\n", "second");

        assertThat(puller().pull("whole", at(), "main").detail()).contains("--squash");
    }

    @Test
    void theFilesChangedAndNotCommittedAreNamed() throws IOException {
        assertThat(puller().changes()).isEmpty();
        Files.writeString(checkout.resolve("README"), "changed\n");
        Files.writeString(checkout.resolve("staged file"), "new\n");
        git(checkout, "add", "staged file");
        Files.writeString(checkout.resolve("untracked"), "left alone\n");

        assertThat(puller().changes()).containsExactlyInAnyOrder("README", "staged file");
    }

    /**
     * Everything a failed pull must leave: the branch, the index, every file, what is under way.
     */
    private Map<String, String> snapshot() throws IOException {
        final Map<String, String> all = new HashMap<>();
        all.put("head", head(checkout));
        all.put("branch", git(checkout, "symbolic-ref", "HEAD"));
        all.put("index", git(checkout, "ls-files", "--stage"));
        all.put("status", git(checkout, "status", "--porcelain"));
        all.put("merge", String.valueOf(Files.exists(checkout.resolve(".git/MERGE_HEAD"))));
        try (var files = Files.walk(checkout)) {
            for (final Path file :
                    files.filter(Files::isRegularFile)
                            .filter(each -> !each.startsWith(checkout.resolve(".git")))
                            .toList()) {
                all.put(file.toString(), Files.readString(file));
            }
        }
        return all;
    }

    private SubtreePull.Result pull() {
        return puller().pull("vendor/lib", at(), "main");
    }

    private SubtreePull puller() {
        return new SubtreePull(
                runner,
                new SourceRemote(
                        runner,
                        url -> GitCredentials.Lease.EMPTY,
                        java.util.function.UnaryOperator.identity(),
                        Duration.ofSeconds(30)),
                checkout,
                Duration.ofSeconds(60));
    }

    private String at() {
        return source.toString();
    }

    private Path repository(final String name, final String person, final String email) {
        final Path made = dir.resolve(name);
        git(dir, "init", "-q", "-b", "main", made.toString());
        git(made, "config", "user.name", person);
        git(made, "config", "user.email", email);
        return made;
    }

    private void commit(
            final Path repository, final String file, final String content, final String message)
            throws IOException {
        Files.createDirectories(
                java.util.Objects.requireNonNull(repository.resolve(file).getParent()));
        Files.writeString(repository.resolve(file), content);
        git(repository, "add", "--", file);
        git(repository, "commit", "-q", "-m", message);
    }

    private static Path hook(final Path folder, final String name, final String line)
            throws IOException {
        Files.createDirectories(folder);
        final Path file = Files.writeString(folder.resolve(name), "#!/bin/sh\n" + line + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
        return file;
    }

    private String head(final Path repository) {
        return git(repository, "rev-parse", "HEAD").strip();
    }

    private String git(final Path in, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git", "-C", in.toString()));
        all.addAll(List.of(arguments));
        return real.runOrFail(Command.of(all)).standardOutput();
    }
}
