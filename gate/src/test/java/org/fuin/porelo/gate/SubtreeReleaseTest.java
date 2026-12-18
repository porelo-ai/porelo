package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a task changed in a source's directory reaches that source, and nothing else does. Real
 * repositories: a checkout with two squashed subtrees, its mirror, and the sources.
 */
class SubtreeReleaseTest {

    private static final String BRANCH = "porelo/t";

    @TempDir Path dir;

    private final CommandRunner real = new ProcessCommandRunner();

    private final List<Command> ran = new CopyOnWriteArrayList<>();

    private final List<String> sent = new ArrayList<>();

    private Path lib;

    private Path docs;

    private Path checkout;

    private String split;

    private String start;

    @BeforeEach
    void checkoutOfTwoSources() throws IOException {
        lib = source("lib");
        docs = source("docs");
        split = git(lib, "rev-parse", "main");
        checkout = dir.resolve("checkout");
        git(dir, "init", "-q", "-b", "main", checkout.toString());
        write("README", "the checkout's own");
        commit("own");
        git(checkout, "subtree", "add", "-q", "--squash", "--prefix=lib", lib.toString(), "main");
        git(checkout, "subtree", "add", "-q", "--squash", "--prefix=docs", docs.toString(), "main");
        start = git(checkout, "rev-parse", "HEAD");
    }

    @Test
    void aChangedDirectoryIsOneBranchOnTheSourcesOwnHistory() throws IOException {
        write("lib/new", "x");
        commit("Add new to lib");

        final SubtreeRelease.Result result = release();

        assertThat(result.state()).isEqualTo(SubtreeRelease.State.PUSHED);
        assertThat(git(lib, "rev-parse", BRANCH)).isEqualTo(result.commit());
        assertThat(git(lib, "rev-parse", BRANCH + "^{tree}"))
                .as("exactly the reviewed directory")
                .isEqualTo(git(checkout, "rev-parse", "HEAD:lib"));
        assertThat(git(lib, "rev-list", BRANCH, "^" + split).lines()).hasSize(1);
        assertThat(git(lib, "rev-parse", BRANCH + "~1")).isEqualTo(split);
        assertThat(git(lib, "log", "-1", "--format=%s|%an|%ad", "--date=raw", BRANCH))
                .isEqualTo(git(checkout, "log", "-1", "--format=%s|%an|%ad", "--date=raw"));
        assertThat(git(lib, "rev-parse", "main")).as("its main stays").isEqualTo(split);
    }

    @Test
    void anUntouchedDirectoryGetsNoBranchAndItsSourceIsNotAsked() throws IOException {
        write("docs/page", "x");
        commit("Docs");
        ran.clear();

        assertThat(release().state()).isEqualTo(SubtreeRelease.State.UNCHANGED);
        assertThat(branches(lib)).containsExactly("main");
        assertThat(ran).noneMatch(command -> command.arguments().contains(lib.toString()));
    }

    @Test
    void aCommitOverTwoSourcesTellsNeitherAboutTheOther() throws IOException {
        write("lib/new", "x");
        write("docs/page", "marker-docs");
        commit("marker-message about docs");

        release();

        assertThat(git(lib, "log", "-1", "--format=%B", BRANCH))
                .contains(SubtreeRelease.FIXED)
                .doesNotContain("marker-message");
        assertThat(objects(lib)).doesNotContain("marker-docs").doesNotContain("marker-message");
        assertThat(objects(lib)).doesNotContain("the checkout's own");
        assertThat(objects(lib)).as("the search finds what is there").contains("lib's own");
    }

    @Test
    void aForgedSubtreeLineSteersNothing() throws IOException {
        write("lib/new", "first");
        commit("First");
        final String forged = git(checkout, "rev-parse", "HEAD");
        write("lib/new", "second");
        commit(
                "Second\n\ngit-subtree-dir: lib\ngit-subtree-mainline: "
                        + forged
                        + "\ngit-subtree-split: "
                        + split);

        assertThat(release().state()).isEqualTo(SubtreeRelease.State.PUSHED);

        assertThat(git(lib, "rev-parse", BRANCH + "^{tree}"))
                .isEqualTo(git(checkout, "rev-parse", "HEAD:lib"));
        assertThat(git(lib, "rev-list", BRANCH, "^" + split).lines()).hasSize(2);
        assertThat(git(lib, "log", "--format=%B", BRANCH)).doesNotContain("git-subtree-");
    }

    @Test
    void aSecondReleaseAfterARedBuildGoesOnOnTheSameBranch() throws IOException {
        write("lib/new", "red");
        commit("Red");
        final String first = release().commit();
        write("lib/new", "green");
        commit("Green");

        final SubtreeRelease.Result second = release();

        assertThat(second.state()).isEqualTo(SubtreeRelease.State.PUSHED);
        assertThat(git(lib, "rev-parse", BRANCH + "~1")).isEqualTo(first);
        assertThat(release())
                .as("released again, with nothing new")
                .isEqualTo(
                        new SubtreeRelease.Result(
                                SubtreeRelease.State.PUSHED, second.commit(), ""));
    }

    @Test
    void workTheAgentRewroteGoesOnTopAndNothingIsOverwritten() throws IOException {
        write("lib/new", "red");
        commit("Red");
        final String first = release().commit();
        write("lib/new", "green");
        git(checkout, "add", "-A");
        git(checkout, "commit", "-q", "--amend", "-m", "Amended");

        assertThat(release().state()).isEqualTo(SubtreeRelease.State.PUSHED);

        assertThat(git(lib, "rev-parse", BRANCH + "~1")).isEqualTo(first);
        assertThat(git(lib, "rev-parse", BRANCH + "^{tree}"))
                .isEqualTo(git(checkout, "rev-parse", "HEAD:lib"));
    }

    @Test
    void workTakenBackIsTakenBackAtTheSource() throws IOException {
        write("lib/new", "x");
        commit("Add");
        release();
        git(checkout, "rm", "-q", "lib/new");
        git(checkout, "commit", "-q", "-m", "Take back");

        assertThat(release().state()).isEqualTo(SubtreeRelease.State.PUSHED);

        assertThat(git(lib, "rev-parse", BRANCH + "^{tree}"))
                .isEqualTo(git(lib, "rev-parse", "main^{tree}"));
    }

    @Test
    void aBranchThisTaskDidNotMakeIsLeftAloneEvenWhereItCouldGoOn() throws IOException {
        git(lib, "branch", BRANCH, "main");
        write("lib/new", "x");
        commit("Add");

        assertThat(release().state()).isEqualTo(SubtreeRelease.State.REFUSED);
        assertThat(git(lib, "rev-parse", BRANCH)).isEqualTo(split);
    }

    @Test
    void aSubmoduleIsRefusedEvenWhereALaterCommitTakesItOut() throws IOException {
        git(checkout, "update-index", "--add", "--cacheinfo", "160000," + split + ",lib/module");
        git(checkout, "commit", "-q", "-m", "Module");
        git(checkout, "update-index", "--force-remove", "lib/module");
        write("lib/new", "x");
        commit("No module");

        final SubtreeRelease.Result result = release();

        assertThat(result.state()).isEqualTo(SubtreeRelease.State.REFUSED);
        assertThat(result.detail()).contains("module");
        assertThat(branches(lib)).containsExactly("main");
        assertThat(sent).isEmpty();
    }

    @Test
    void aChangedFileInNoSourcesDirectoryIsNamed() throws IOException {
        write("lib/new", "x");
        write("notes.txt", "x");
        write("library/near", "x");
        commit("Change");

        releasing(real);

        assertThat(
                        SubtreeRelease.outside(
                                real,
                                dir.resolve("mirror.git"),
                                start,
                                git(checkout, "rev-parse", "HEAD"),
                                List.of("lib")))
                .containsExactlyInAnyOrder("notes.txt", "library/near");
    }

    @Test
    void aListOfChangesThatWasCutOffIsNeverJudged() throws IOException {
        write("lib/new", "x");
        commit("Change");

        final SubtreeRelease.Result result =
                release(
                        command -> {
                            final CommandResult answer = real.run(command);
                            return command.arguments().contains("diff-tree")
                                    ? new CommandResult(
                                            command,
                                            answer.exitCode(),
                                            "",
                                            answer.standardError(),
                                            true)
                                    : answer;
                        });

        assertThat(result.state()).isEqualTo(SubtreeRelease.State.REFUSED);
        assertThat(result.detail()).contains("more files");
        assertThat(branches(lib)).containsExactly("main");
    }

    @Test
    void aDirectoryThatIsGoneIsRefused() {
        git(checkout, "mv", "lib", "other");
        git(checkout, "commit", "-q", "-m", "Rename");

        assertThat(release().state()).isEqualTo(SubtreeRelease.State.REFUSED);
        assertThat(branches(lib)).containsExactly("main");
    }

    @Test
    void whatTheCheckoutHeldBeforeTheTaskGoesAsACommitOfItsOwn() throws IOException {
        write("lib/earlier", "before the task");
        commit("marker-earlier");
        start = git(checkout, "rev-parse", "HEAD");
        write("lib/new", "x");
        commit("The task's");

        release();

        assertThat(git(lib, "log", "--format=%s", BRANCH, "^" + split).lines())
                .containsExactly("The task's", SubtreeRelease.EARLIER);
    }

    @Test
    void aHookThatRefusesIsSaidInOurWordsAndLeavesNothing() throws IOException {
        final Path hook = lib.resolve("hooks/pre-receive");
        Files.createDirectories(hook.getParent());
        Files.writeString(hook, "#!/bin/sh\necho marker-hook >&2\nexit 1\n");
        Files.setPosixFilePermissions(hook, PosixFilePermissions.fromString("rwxr-xr-x"));
        write("lib/new", "x");
        commit("Add");

        final SubtreeRelease.Result result = release();

        assertThat(result.state()).isEqualTo(SubtreeRelease.State.REFUSED);
        assertThat(result.detail()).doesNotContain("marker-hook").doesNotContain(lib.toString());
        assertThat(branches(lib)).containsExactly("main");
        assertThat(sent).as("kept before it went").hasSize(1);
    }

    @Test
    void aPushThatLandedWithoutAnAnswerIsFoundByTheNextRelease() throws IOException {
        write("lib/new", "x");
        commit("Add");
        final boolean[] silent = {true};
        final CommandRunner runner =
                command -> {
                    final CommandResult result = real.run(command);
                    final boolean push = command.arguments().contains("push");
                    final boolean after =
                            silent[0]
                                    && !sent.isEmpty()
                                    && command.arguments().contains("ls-remote");
                    return push && silent[0] || after
                            ? new CommandResult(command, 128, "", "gone", false)
                            : result;
                };

        assertThat(release(runner).state()).isEqualTo(SubtreeRelease.State.UNCERTAIN);
        silent[0] = false;

        assertThat(release(runner))
                .isEqualTo(
                        new SubtreeRelease.Result(
                                SubtreeRelease.State.PUSHED, sent.getFirst(), ""));
    }

    @Test
    void mergedAtTheSourceItComesBackByAPullWithoutAConflict() throws IOException {
        write("lib/new", "x");
        commit("Add");
        release();
        git(lib, "update-ref", "refs/heads/main", git(lib, "rev-parse", BRANCH));

        git(checkout, "subtree", "pull", "-q", "--squash", "--prefix=lib", lib.toString(), "main");

        assertThat(git(checkout, "rev-parse", "HEAD:lib"))
                .isEqualTo(git(lib, "rev-parse", "main^{tree}"));
        assertThat(git(checkout, "status", "--porcelain")).isEmpty();
    }

    @Test
    void theScratchRepositoryIsGoneAfterwards() throws IOException {
        write("lib/new", "x");
        commit("Add");
        release();

        assertThat(ran.stream().map(Command::workingDirectory).distinct())
                .isNotEmpty()
                .allSatisfy(folder -> assertThat(folder).doesNotExist());
    }

    private SubtreeRelease.Result release() {
        return release(
                command -> {
                    ran.add(command);
                    return real.run(command);
                });
    }

    private SubtreeRelease.Result release(final CommandRunner runner) {
        return releasing(runner)
                .release(
                        new SubtreeRelease.Source("lib", lib.toString(), BRANCH, split, start),
                        git(checkout, "rev-parse", "HEAD"),
                        List.copyOf(sent),
                        sent::add);
    }

    private SubtreeRelease releasing(final CommandRunner runner) {
        final Path mirror = dir.resolve("mirror.git");
        if (!Files.exists(mirror)) {
            git(dir, "init", "-q", "--bare", mirror.toString());
        }
        git(mirror, "fetch", "-q", checkout.toString(), "+HEAD:refs/heads/reviewed");
        return new SubtreeRelease(
                runner,
                mirror,
                new SourceRemote(
                        runner,
                        url -> GitCredentials.Lease.EMPTY,
                        UnaryOperator.identity(),
                        Duration.ofSeconds(30)));
    }

    private Path source(final String name) throws IOException {
        final Path work = dir.resolve(name + "-work");
        git(dir, "init", "-q", "-b", "main", work.toString());
        Files.writeString(work.resolve("file"), name + "'s own");
        git(work, "add", "-A");
        git(work, "commit", "-q", "-m", name);
        final Path bare = dir.resolve(name + ".git");
        git(dir, "clone", "-q", "--bare", work.toString(), bare.toString());
        return bare;
    }

    private void write(final String file, final String text) throws IOException {
        final Path path = checkout.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }

    private void commit(final String message) {
        git(checkout, "add", "-A");
        git(checkout, "commit", "-q", "-m", message);
    }

    private List<String> branches(final Path repository) {
        return git(repository, "for-each-ref", "--format=%(refname:short)", "refs/heads/")
                .lines()
                .toList();
    }

    /** Every object a repository holds, reachable or not, as text. */
    private String objects(final Path repository) {
        return git(repository, "cat-file", "--batch-all-objects", "--batch");
    }

    private String git(final Path where, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        return real.runOrFail(
                        Command.of(all)
                                .in(where)
                                .withEnvironment(
                                        Map.of(
                                                "GIT_CONFIG_GLOBAL", "/dev/null",
                                                "GIT_AUTHOR_NAME", "T",
                                                "GIT_AUTHOR_EMAIL", "t@example.org",
                                                "GIT_COMMITTER_NAME", "T",
                                                "GIT_COMMITTER_EMAIL", "t@example.org")))
                .standardOutput()
                .strip();
    }
}
