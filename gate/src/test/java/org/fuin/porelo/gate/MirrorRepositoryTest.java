package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.junit.jupiter.api.Test;

/** Creating, seeding and refreshing the mirror. */
class MirrorRepositoryTest extends GitGateFixture {

    @Test
    void aCloneThatFailsLeavesNoMirrorDirectoryBehind() {
        final Path seeded = root.resolve("seeded.git");
        final GitGate gate =
                new GitGate(
                        withGitConfig(Path.of("/dev/null")),
                        seeded,
                        GateMode.GATEKEEPING,
                        null,
                        root.resolve("no-such-upstream.git").toString());

        assertThatThrownBy(gate::initialize)
                .as("there is nothing to clone")
                .isInstanceOf(GateException.class);
        assertThat(seeded).as("the mirror made for the clone is taken away").doesNotExist();
    }

    @Test
    void aSeedWhoseCloneFailsLeavesNeitherMirrorNorItsSiblingBehind() throws IOException {
        final Path gates = root.resolve("gates");
        final GitGate gate =
                new GitGate(
                        withGitConfig(Path.of("/dev/null")),
                        gates.resolve("seeded.git"),
                        GateMode.GATEKEEPING,
                        null,
                        root.resolve("no-such-upstream.git").toString());

        assertThatThrownBy(gate::initialize)
                .as("there is nothing to clone")
                .isInstanceOf(GateException.class);
        assertThat(entries(gates)).as("what the failed clone left beside the mirror").isEmpty();
    }

    @Test
    void aSeedWhoseLendingFailsLeavesNeitherMirrorNorItsSiblingBehind() throws IOException {
        final Path gates = root.resolve("gates");
        final GitGate gate =
                new GitGate(
                                withGitConfig(Path.of("/dev/null")),
                                gates.resolve("seeded.git"),
                                GateMode.GATEKEEPING,
                                null,
                                upstreamWithMain().toString())
                        .using(
                                url -> {
                                    throw new GateException("nothing to lend for " + url);
                                });

        assertThatThrownBy(gate::initialize)
                .as("the lending refused")
                .isInstanceOf(GateException.class)
                .hasMessageContaining("nothing to lend");
        assertThat(entries(gates)).as("what the refused seed left beside the mirror").isEmpty();
    }

    @Test
    void aMirrorThatAppearsWhileTheCloneRunsIsKept() throws IOException {
        // Two starts of one repository at once: the one that finished first serves its tasks.
        final Path gates = Files.createDirectories(root.resolve("gates"));
        final Path seeded = gates.resolve("seeded.git");
        final CommandRunner git = withGitConfig(Path.of("/dev/null"));
        final java.util.concurrent.atomic.AtomicBoolean raced =
                new java.util.concurrent.atomic.AtomicBoolean();
        final CommandRunner racing =
                command -> {
                    if (command.arguments().contains("clone") && raced.compareAndSet(false, true)) {
                        git.runOrFail(
                                Command.of(
                                        "git",
                                        "init",
                                        "--bare",
                                        "--initial-branch=main",
                                        seeded.toString()));
                        try {
                            Files.writeString(seeded.resolve("the-other-start"), "");
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                    }
                    return git.run(command);
                };
        final GitGate gate =
                new GitGate(
                        racing, seeded, GateMode.GATEKEEPING, null, upstreamWithMain().toString());

        gate.initialize();

        assertThat(seeded.resolve("the-other-start"))
                .as("the mirror the other start made is the one there")
                .exists();
        assertThat(entries(gates))
                .as("only the mirror, no sibling of this start's")
                .containsExactly("seeded.git");
    }

    @Test
    void aMirrorSeededFromALocalCloneSharesNoFileWithIt() throws Exception {
        final Path clone = Files.createDirectories(root.resolve("persons-clone"));
        git(clone, "init", "-q", "--initial-branch=main");
        git(clone, "config", "user.email", "a@example.test");
        git(clone, "config", "user.name", "a");
        Files.writeString(clone.resolve("file"), "the person's");
        git(clone, "add", "file");
        git(clone, "commit", "-q", "-m", "one");

        new GitGate(
                        withGitConfig(Path.of("/dev/null")),
                        root.resolve("seeded.git"),
                        GateMode.GATEKEEPING,
                        null,
                        clone.toString())
                .initialize();

        try (var objects = Files.walk(clone.resolve(".git/objects"))) {
            for (final Path object : objects.filter(Files::isRegularFile).toList()) {
                assertThat((int) Files.getAttribute(object, "unix:nlink"))
                        .as("%s has one name", object)
                        .isEqualTo(1);
            }
        }
    }

    @Test
    void refreshingTakesTheUpstreamsRepairedDefaultBranch() throws IOException {
        // Fixing the upstream must repair a mirror that otherwise keeps choosing the wrong image.
        final Path upstream = upstreamWithMain();
        git(upstream, "symbolic-ref", "HEAD", "refs/heads/master");
        final GitGate gate =
                new GitGate(
                        withGitConfig(Path.of("/dev/null")),
                        mirror,
                        GateMode.GATEKEEPING,
                        upstream.toString());
        gate.initialize();
        git(upstream, "symbolic-ref", "HEAD", "refs/heads/main");

        assertThat(gate.refresh()).as("fetching the repaired upstream succeeds").isEmpty();
        assertThat(git(mirror, "symbolic-ref", "HEAD").standardOutput().strip())
                .as("the mirror takes the upstream's repaired default branch")
                .isEqualTo("refs/heads/main");
    }

    @Test
    void refreshingKeepsHeadWhenTheUpstreamsDefaultWasNotFetched() throws IOException {
        // A default moving after fetch must not make a usable mirror point to an absent branch.
        final Path upstream = upstreamWithMain();
        final CommandRunner isolated = withGitConfig(Path.of("/dev/null"));
        final CommandRunner changingUpstream =
                command -> {
                    final CommandResult result = isolated.run(command);
                    if (command.arguments().contains("fetch")) {
                        git(upstream, "branch", "later", "main");
                        git(upstream, "symbolic-ref", "HEAD", "refs/heads/later");
                    }
                    return result;
                };
        final GitGate gate =
                new GitGate(changingUpstream, mirror, GateMode.GATEKEEPING, upstream.toString());
        gate.initialize();

        assertThat(gate.refresh())
                .as("an absent upstream default does not fail the fetch")
                .isEmpty();
        assertThat(git(mirror, "symbolic-ref", "HEAD").standardOutput().strip())
                .as("the mirror keeps its usable default when the new branch is absent")
                .isEqualTo("refs/heads/main");
    }

    @Test
    void aSeedWhoseHeadIsATaskBranchLeavesTheMirrorOnOneItHolds() throws IOException {
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/bugfix/porelo/other");
        git(
                root,
                "--git-dir",
                upstream.toString(),
                "symbolic-ref",
                "HEAD",
                "refs/heads/bugfix/porelo/other");
        final GitGate gate =
                new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString())
                        .taskBranches(
                                new org.fuin.porelo.core.project.BranchScheme(
                                        "bugfix/porelo/{task}", "^bugfix/porelo/.+$"));

        gate.initialize();

        assertThat(gate.branches()).containsOnlyKeys("main");
        assertThat(
                        git(root, "--git-dir", mirror.toString(), "symbolic-ref", "HEAD")
                                .standardOutput()
                                .strip())
                .as("not a task branch that is gone")
                .isEqualTo("refs/heads/main");
    }

    @Test
    void underAProjectsSchemeABranchGoneFromTheUpstreamGoesFromTheMirror() throws IOException {
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        final GitGate gate =
                gate(GateMode.GATEKEEPING, upstream.toString())
                        .taskBranches(
                                new org.fuin.porelo.core.project.BranchScheme(
                                        "bugfix/porelo/{task}", "^bugfix/porelo/.+$"));
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/feature/x");
        assertThat(gate.refresh()).isEmpty();
        assertThat(gate.branches()).containsOnlyKeys("main", "feature/x");

        git(seed, "push", "--quiet", upstream.toString(), ":refs/heads/feature/x");
        assertThat(gate.refresh()).isEmpty();

        assertThat(gate.branches()).containsOnlyKeys("main");
    }

    @Test
    void seedsFromOneRepositoryAndStillForwardsToAnother() {

        // Why seed and upstream are separate fields: a mirror seeded from a checkout on this
        // machine must never become the place an approved push is sent.
        final Path seed = root.resolve("seed");
        git(root, "init", "--initial-branch=main", seed.toString());
        runner.runOrFail(
                new Command(
                        List.of("git", "commit", "--allow-empty", "-m", "seeded"),
                        seed,
                        Map.of(
                                "GIT_AUTHOR_NAME",
                                "Test",
                                "GIT_AUTHOR_EMAIL",
                                "test@example.com",
                                "GIT_COMMITTER_NAME",
                                "Test",
                                "GIT_COMMITTER_EMAIL",
                                "test@example.com"),
                        null));

        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());

        final GitGate gate =
                new GitGate(
                        runner, mirror, GateMode.GATEKEEPING, upstream.toString(), seed.toString());
        gate.initialize();

        assertThat(gate.resolves("refs/heads/main")).isTrue();
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                mirror.toString(),
                                                "log",
                                                "--oneline",
                                                "main"))
                                .standardOutput())
                .contains("seeded");
        // The seed is a working checkout, and nothing may be pushed into it.
        assertThat(gate.seededFrom()).isEqualTo(seed.toString());
    }

    @Test
    void reportsThatAnEmptyMirrorCameFromNowhere() {

        // The negative case: a mirror created empty has no origin, and inventing one would make the
        // report worse than absent.
        final GitGate gate = new GitGate(runner, mirror, GateMode.GATEKEEPING, null);
        gate.initialize();

        assertThat(gate.seededFrom()).isNull();
    }

    // Harm: the list of waiting work prints the password an earlier mirror was cloned with.
    @Test
    void aMirrorMadeWithACredentialIsNamedWithoutIt() {
        final GitGate gate = new GitGate(runner, mirror, GateMode.GATEKEEPING, null);
        gate.initialize();

        git(mirror, "config", "remote.origin.url", "https://me:marker-secret@f.example/a.git");
        assertThat(gate.seededFrom()).isEqualTo("https://f.example/a.git");

        git(mirror, "config", "remote.origin.url", "https://me:pa/marker-secret@f.example/a.git");
        assertThat(gate.seededFrom()).isEqualTo("an address that may hold a password");
    }

    @Test
    void seedsFromTheUpstreamWhenNoSeparateSeedIsGiven() {

        // The four-argument constructor has to keep behaving as it always did.
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());

        new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString()).initialize();

        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                mirror.toString(),
                                                "config",
                                                "--get",
                                                "remote.origin.url"))
                                .standardOutput()
                                .strip())
                .isEqualTo(upstream.toString());
    }

    @Test
    void bringsTheMirrorsBranchesUpToTheUpstreamBeforeATaskStartsFromThemAndKeepsWhatWaits()
            throws Exception {

        // Approved work goes to the upstream, never into the mirror: without this the next task
        // started from the old base, and its forward was refused as no fast-forward (found on a
        // real repository, 2026-10-01).
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit("first.txt", "first");
        git(work, "push", upstream.toString(), "HEAD:main");

        final GitGate gate = new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString());
        gate.initialize();
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "waiting");
        makeCommit("second.txt", "approved and forwarded elsewhere");
        git(work, "push", upstream.toString(), "HEAD:main");
        final String forwarded =
                runner.runOrFail(Command.of("git", "-C", work.toString(), "rev-parse", "HEAD"))
                        .standardOutput()
                        .strip();

        assertThat(gate.refresh()).isEmpty();

        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                mirror.toString(),
                                                "rev-parse",
                                                "refs/heads/main"))
                                .standardOutput()
                                .strip())
                .isEqualTo(forwarded);
        assertThat(gate.resolves(GitGate.INCOMING + "waiting"))
                .as("what waits for review is kept")
                .isTrue();
    }

    @Test
    void anOfflineMirrorIsNeverBroughtUpToAnything() throws Exception {
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit("first.txt", "first");
        git(work, "push", upstream.toString(), "HEAD:main");
        final GitGate gate = new GitGate(runner, mirror, GateMode.OFFLINE, upstream.toString());
        gate.initialize();
        final String before =
                runner.runOrFail(
                                Command.of(
                                        "git",
                                        "--git-dir",
                                        mirror.toString(),
                                        "rev-parse",
                                        "refs/heads/main"))
                        .standardOutput()
                        .strip();
        makeCommit("second.txt", "elsewhere");
        git(work, "push", upstream.toString(), "HEAD:main");

        assertThat(gate.refresh()).isEmpty();
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                mirror.toString(),
                                                "rev-parse",
                                                "refs/heads/main"))
                                .standardOutput()
                                .strip())
                .isEqualTo(before);
    }

    @Test
    void seedsThroughTheLendingAsEveryOtherCallToTheUpstreamDoes() {

        // An ssh seed needs the machine's host-key policy and its known hosts, which only the
        // lending gives. The first clone went without, so a host this machine had vouched for
        // failed and the task had no gate.
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final java.util.List<String> asked = new java.util.ArrayList<>();
        final boolean[] closed = {false};
        final GitCredentials lending =
                url -> {
                    asked.add(url);
                    return new GitCredentials.Lease() {

                        @Override
                        public java.util.Map<String, String> environment() {
                            return java.util.Map.of(
                                    "GIT_CONFIG_COUNT",
                                    "1",
                                    "GIT_CONFIG_KEY_0",
                                    "porelo.lent",
                                    "GIT_CONFIG_VALUE_0",
                                    "yes");
                        }

                        @Override
                        public java.util.List<String> arguments() {
                            return java.util.List.of();
                        }

                        @Override
                        public void close() {
                            closed[0] = true;
                        }
                    };
                };

        new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString())
                .using(lending)
                .initialize();

        assertThat(asked).containsExactly(upstream.toString());
        assertThat(closed[0]).isTrue();
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                mirror.toString(),
                                                "config",
                                                "--get",
                                                "remote.origin.url"))
                                .standardOutput()
                                .strip())
                .isEqualTo(upstream.toString());
    }

    private MirrorRepository repositoryOf(
            final Path at,
            final String upstream,
            final org.fuin.porelo.core.project.BranchScheme scheme,
            final java.util.concurrent.atomic.AtomicInteger leases) {
        return new MirrorRepository(
                new MirrorAccess(runner, at),
                GateMode.GATEKEEPING,
                upstream,
                upstream,
                () ->
                        url -> {
                            leases.incrementAndGet();
                            return GitCredentials.Lease.EMPTY;
                        },
                () -> scheme);
    }

    @Test
    void aRefreshUnderTheDefaultSchemeAndOneUnderAProjectsOwnKeepATasksBranchOut()
            throws IOException {
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/porelo/task-1");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/bugfix/porelo/task-2");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/feature/x");
        final var own =
                new org.fuin.porelo.core.project.BranchScheme(
                        "bugfix/porelo/{task}", "^bugfix/porelo/.+$");
        final var leases = new java.util.concurrent.atomic.AtomicInteger();

        final MirrorRepository byDefault =
                repositoryOf(
                        root.resolve("a.git"),
                        upstream.toString(),
                        org.fuin.porelo.core.project.BranchScheme.DEFAULT,
                        leases);
        byDefault.initialize();
        final MirrorRepository byOwn =
                repositoryOf(root.resolve("b.git"), upstream.toString(), own, leases);
        byOwn.initialize();

        assertThat(byDefault.refresh()).isEmpty();
        assertThat(byOwn.refresh()).isEmpty();

        assertThat(byDefault.branches())
                .as("the default scheme keeps what the approved namespace names out")
                .containsOnlyKeys("main", "bugfix/porelo/task-2", "feature/x");
        assertThat(byOwn.branches())
                .as("a project's own scheme keeps its own pattern out, and the approved namespace")
                .containsOnlyKeys("main", "feature/x");
        assertThat(leases.get()).as("each path asked the lending").isPositive();
    }

    @Test
    void aRepositoryMadeForARestoreTakesNoCredentialLeaseWhereTheOriginalDoes() throws IOException {
        final Path upstream = upstreamWithMain();
        final var leases = new java.util.concurrent.atomic.AtomicInteger();
        final MirrorRepository original =
                repositoryOf(
                        root.resolve("c.git"),
                        upstream.toString(),
                        org.fuin.porelo.core.project.BranchScheme.DEFAULT,
                        leases);
        original.initialize();
        final int afterInitialize = leases.get();

        original.refresh();
        final int afterRefresh = leases.get();
        original.restoringAt(root.resolve("c.git")).refresh();

        assertThat(afterRefresh).as("the original asks").isGreaterThan(afterInitialize);
        assertThat(leases.get())
                .as("the one made for a restore never does")
                .isEqualTo(afterRefresh);
    }

    @Test
    void aRepositoryMadeForARestoreKeepsTheProjectsScheme() throws IOException {
        final var own =
                new org.fuin.porelo.core.project.BranchScheme(
                        "bugfix/porelo/{task}", "^bugfix/porelo/.+$");
        final MirrorRepository original =
                repositoryOf(
                        root.resolve("d.git"),
                        null,
                        own,
                        new java.util.concurrent.atomic.AtomicInteger());

        assertThat(original.taskBranch("refs/heads/bugfix/porelo/x")).isTrue();
        assertThat(
                        original.restoringAt(root.resolve("e.git"))
                                .taskBranch("refs/heads/bugfix/porelo/x"))
                .isTrue();
        assertThat(original.restoringAt(root.resolve("e.git")).taskBranch("refs/heads/feature/x"))
                .isFalse();
    }
}
