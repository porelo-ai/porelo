package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.junit.jupiter.api.Test;

/** Checkouts, reading copies and bundles of what waits. */
class PendingReadingsTest extends GitGateFixture {

    @Test
    void aBundleForANewBranchLeavesOutWhatTheMirrorsBranchesHold() throws IOException {

        // The target branch does not exist in the mirror yet, as for a push to a new task branch:
        // the bundle must still require the mirror's main instead of carrying its history.
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pendingEnrolment(gate);
        final String main = git(mirror, "rev-parse", "refs/heads/main").standardOutput().strip();

        final Path bundle = root.resolve("new-branch.bundle");
        gate.bundle("enroll-second", bundle);

        final String header =
                new String(
                        Files.readAllBytes(bundle), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertThat(header)
                .as("the mirror's main is a prerequisite, not part of the bundle")
                .contains("\n-" + main);
    }

    @Test
    void aBundleForABranchAtACommitTheMirrorHoldsCarriesThatCommitAlone() throws IOException {

        // A new task branch at main's own commit: git refuses an empty bundle, and the person
        // still fetches the pending ref, so the bundle holds the tip and none of its history.
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pendingEnrolment(gate);
        final String enrolment =
                git(mirror, "rev-parse", GitGate.INCOMING + "enroll-second")
                        .standardOutput()
                        .strip();
        git(mirror, "update-ref", "refs/heads/main", enrolment);
        final String parent = git(mirror, "rev-parse", enrolment + "^").standardOutput().strip();

        final Path bundle = root.resolve("held.bundle");
        gate.bundle("enroll-second", bundle);

        final String header =
                new String(
                        Files.readAllBytes(bundle), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertThat(header).as("the parent is only a prerequisite").contains("\n-" + parent);
        final Path person = root.resolve("person-held");
        git(root, "clone", "--quiet", upstream.toString(), person.toString());
        git(person, "fetch", "--quiet", bundle.toString(), GitGate.INCOMING + "enroll-second");
        assertThat(git(person, "rev-parse", "FETCH_HEAD").standardOutput().strip())
                .as("the pending ref is fetched from the bundle")
                .isEqualTo(enrolment);
    }

    @Test
    void aPendingRootCommitHeldByABranchBundlesAndFetches() throws IOException {

        // A root commit has no parent to exclude and a branch already holds it: the bundle still
        // exists and the person still fetches the pending ref from it.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        git(root, "init", "--quiet", "--initial-branch=main", work.toString());
        makeCommit("first.txt", "first\n");
        final String first = git(work, "rev-parse", "HEAD").standardOutput().strip();
        git(work, "push", "--quiet", mirror.toString(), "HEAD:" + GitGate.INCOMING + "rooted");
        git(work, "push", "--quiet", mirror.toString(), "HEAD:refs/heads/main");
        assertThat(gate.pending()).containsExactly("rooted");

        final Path bundle = root.resolve("rooted.bundle");
        assertThat(gate.bundle("rooted", bundle)).isPositive();

        final Path person = root.resolve("person-rooted");
        git(root, "init", "--quiet", person.toString());
        git(person, "fetch", "--quiet", bundle.toString(), GitGate.INCOMING + "rooted");
        assertThat(git(person, "rev-parse", "FETCH_HEAD").standardOutput().strip())
                .as("the pending ref is fetched from the bundle")
                .isEqualTo(first);
    }

    @Test
    void aBundleOnlyRequiresThePendingCommitsParentWhateverOtherBranchesHold() throws IOException {

        // main holds the pending commit's parent; b holds other commits. Only the parent is a
        // prerequisite, and a clone that has main takes the bundle.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        git(root, "init", "--quiet", "--initial-branch=main", work.toString());
        makeCommit("base.txt", "base\n");
        git(work, "checkout", "--quiet", "-b", "b");
        makeCommit("other-1.txt", "one\n");
        makeCommit("other-2.txt", "two\n");
        git(work, "checkout", "--quiet", "main");
        makeCommit("main.txt", "main\n");
        final String parent = git(work, "rev-parse", "HEAD").standardOutput().strip();
        git(work, "push", "--quiet", mirror.toString(), "main:refs/heads/main");
        git(work, "push", "--quiet", mirror.toString(), "b:refs/heads/b");
        makeCommit("pending.txt", "pending\n");
        final String pending = git(work, "rev-parse", "HEAD").standardOutput().strip();
        git(work, "push", "--quiet", mirror.toString(), "HEAD:" + GitGate.INCOMING + "grown");
        assertThat(gate.pending()).containsExactly("grown");

        final Path bundle = root.resolve("grown.bundle");
        gate.bundle("grown", bundle);

        final List<String> prerequisites =
                new String(Files.readAllBytes(bundle), java.nio.charset.StandardCharsets.ISO_8859_1)
                        .lines()
                        .takeWhile(line -> !line.isEmpty())
                        .filter(line -> line.startsWith("-"))
                        .map(line -> line.substring(1, 41))
                        .toList();
        assertThat(prerequisites)
                .as("only the parent on main, nothing of b")
                .containsExactly(parent);
        final Path person = root.resolve("person-grown");
        git(root, "init", "--quiet", person.toString());
        git(person, "fetch", "--quiet", mirror.toString(), "refs/heads/main:refs/heads/main");
        git(person, "fetch", "--quiet", bundle.toString(), GitGate.INCOMING + "grown");
        assertThat(git(person, "rev-parse", "FETCH_HEAD").standardOutput().strip())
                .as("the pending ref is fetched from the bundle")
                .isEqualTo(pending);
    }

    @Test
    void checkoutMaterialisesTheWorkSomebodyCanOpen() throws Exception {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");

        final Path opened = root.resolve("opened");
        gate.checkout("shell", opened);

        assertThat(opened.resolve("one.txt")).exists();
        assertThat(opened.resolve(".git")).isDirectory();
    }

    @Test
    void aCheckoutHasNowhereToPushExceptBackToTheGate() throws Exception {

        // Not a restriction that can be forgotten - an address that is not there. The unsafe path
        // is "fetch it into your own checkout and push", and this copy simply has no upstream to
        // push to.
        //
        // The gate is built WITH an upstream on purpose. Written against a gate that had none, this
        // test passed while a mutation added the upstream as a remote - it was asserting against a
        // fixture that could not have failed.
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--quiet", "--bare", "--initial-branch=main", upstream.toString());
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushWork("shell", "one.txt");
        final Path opened = root.resolve("opened");
        gate.checkout("shell", opened);

        final String remotes = git(opened, "remote", "-v").standardOutput();
        assertThat(remotes).contains("porelo").contains(mirror.toString());
        assertThat(remotes.lines().map(line -> line.split("\\s+")[0]).distinct())
                .as("the mirror and nothing else")
                .containsExactly("porelo");
    }

    @Test
    void noHookRunsInACheckout() throws Exception {

        // An agent's work is about to be opened in an editor that runs git on it, and a hook is
        // code that runs without being read. Proved by putting one where git would find it and
        // showing it does not fire.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");
        final Path opened = root.resolve("opened");
        gate.checkout("shell", opened);

        final Path hooks =
                Path.of(git(opened, "config", "core.hooksPath").standardOutput().strip());
        assertThat(hooks).as("hooks come from a directory of our own").isDirectory();
        assertThat(hooks.toFile().list()).as("and it is empty").isEmpty();
    }

    @Test
    void aCheckoutIsDetachedSoNothingLooksLikeWorkToContinue() throws Exception {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");
        final Path opened = root.resolve("opened");
        gate.checkout("shell", opened);

        // Asked without runOrFail: a non-zero exit IS the assertion here, and the helper would turn
        // the thing being proved into a thrown error.
        assertThat(
                        runner.run(
                                        new Command(
                                                List.of("git", "symbolic-ref", "--quiet", "HEAD"),
                                                opened,
                                                Map.of(),
                                                null))
                                .successful())
                .as("HEAD names no branch")
                .isFalse();
    }

    @Test
    void refusesToWriteIntoSomethingThatIsAlreadyThere() throws Exception {

        // Mixing an agent's work into a directory somebody already has is the accident this whole
        // requirement is about, arriving through the command meant to prevent it.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");
        final Path occupied = root.resolve("occupied");
        java.nio.file.Files.createDirectories(occupied);

        assertThatThrownBy(() -> gate.checkout("shell", occupied))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("already exists");
    }

    @Test
    void refusesARefNobodyPushed() throws Exception {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);

        assertThatThrownBy(() -> gate.checkout("never-pushed", root.resolve("opened")))
                .isInstanceOf(GateException.class);
    }

    @Test
    void aReadingCopyIsTheBranchTheMirrorsHeadNamesNotAStaleMain() throws IOException {
        // An upstream that moved its default to trunk keeps an old main the mirror still holds.
        mirrorWithTrunkAndAStaleMain();
        final Path into = root.resolve("read").resolve("shop");

        new GitGate(runner, mirror, GateMode.GATEKEEPING, null).readMain(into);

        assertThat(tree(into)).containsExactly("", "current.txt", "project.yml");
    }

    @Test
    void aReadingCopyIsMainWhenTheMirrorsHeadNamesATasksBranch() throws IOException {
        mirrorWithTrunkAndAStaleMain();
        git(mirror, "branch", "porelo/some-task", "refs/heads/trunk");
        git(mirror, "symbolic-ref", "HEAD", "refs/heads/porelo/some-task");
        final Path into = root.resolve("read").resolve("shop");

        new GitGate(runner, mirror, GateMode.GATEKEEPING, null).readMain(into);

        assertThat(tree(into)).as("never what a task pushed").containsExactly("", "project.yml");
    }

    @Test
    void aReadingCopyIsStreamedAndLeavesNothingBesideIt() throws IOException {
        // A repository named like the archive a copy once wrote beside itself, already read.
        upstreamWithMain();
        git(
                root,
                "clone",
                "--quiet",
                "--bare",
                root.resolve("upstream.git").toString(),
                mirror.toString());
        final Path read = Files.createDirectories(root.resolve("read"));
        Files.createDirectories(read.resolve("shop.tar").resolve("src"));
        Files.writeString(read.resolve("shop.tar").resolve("src").resolve("kept"), "mine\n");

        new GitGate(runner, mirror, GateMode.GATEKEEPING, null).readMain(read.resolve("shop"));

        assertThat(tree(read))
                .as("the other repository untouched, and no file of the copy beside it")
                .containsExactly(
                        "",
                        "shop",
                        "shop.tar",
                        "shop.tar/src",
                        "shop.tar/src/kept",
                        "shop/project.yml");
    }

    @Test
    void aReadingCopyIsReadableByEveryoneWhateverTheUmaskOfItsMaker() throws IOException {
        // porelod runs with umask 077; the copy is written as the person, who is root in the
        // container, and the agent there is another uid that must read all of it.
        upstreamWithMain();
        git(
                root,
                "clone",
                "--quiet",
                "--bare",
                root.resolve("upstream.git").toString(),
                mirror.toString());
        final CommandRunner strict =
                command -> {
                    final List<String> wrapped = new java.util.ArrayList<>();
                    wrapped.addAll(List.of("sh", "-c", "umask 077; exec \"$@\"", "strict"));
                    wrapped.addAll(command.arguments());
                    return runner.run(
                            new Command(
                                    wrapped,
                                    command.workingDirectory(),
                                    command.environment(),
                                    command.input(),
                                    command.inheritsEnvironment(),
                                    command.binaryInput()));
                };
        final Path into = root.resolve("read").resolve("shop");

        new GitGate(strict, mirror, GateMode.GATEKEEPING, null).readMain(into);

        try (var each = Files.walk(into)) {
            for (final Path path : each.toList()) {
                final var modes = Files.getPosixFilePermissions(path);
                assertThat(modes)
                        .as("%s is read by the agent's uid, which is no owner", path)
                        .contains(
                                java.nio.file.attribute.PosixFilePermission.OTHERS_READ,
                                java.nio.file.attribute.PosixFilePermission.GROUP_READ);
                if (Files.isDirectory(path)) {
                    assertThat(modes)
                            .as("%s is entered by the agent's uid", path)
                            .contains(
                                    java.nio.file.attribute.PosixFilePermission.OTHERS_EXECUTE,
                                    java.nio.file.attribute.PosixFilePermission.GROUP_EXECUTE);
                }
            }
        }
    }
}
