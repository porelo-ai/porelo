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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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
                () -> scheme,
                () -> null);
    }

    private static final org.fuin.porelo.core.project.BranchScheme OWN =
            new org.fuin.porelo.core.project.BranchScheme(
                    "bugfix/porelo/{task}", "^bugfix/porelo/.+$");

    /** The git verbs that reach the upstream, in the order they ran. */
    private final List<String> asked =
            java.util.Collections.synchronizedList(new java.util.ArrayList<>());

    private CommandRunner counting(final CommandRunner git) {
        return command -> {
            for (final String verb : List.of("ls-remote", "fetch")) {
                if (command.arguments().contains(verb)) {
                    asked.add(verb);
                }
            }
            return git.run(command);
        };
    }

    private GitGate counted(final Path upstream, final boolean own) {
        return counted(upstream, own, withGitConfig(Path.of("/dev/null")));
    }

    private GitGate counted(final Path upstream, final boolean own, final CommandRunner git) {
        final GitGate gate =
                new GitGate(counting(git), mirror, GateMode.GATEKEEPING, upstream.toString());
        if (own) {
            gate.taskBranches(OWN);
        }
        gate.initialize();
        asked.clear();
        return gate;
    }

    private String at(final Path repository, final String ref) {
        return git(root, "--git-dir", repository.toString(), "rev-parse", ref)
                .standardOutput()
                .strip();
    }

    // Harm: every start asks each host twice for nothing, seconds for each repository.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anUnchangedUpstreamIsAskedOnceAndNotFetched(final boolean own) throws IOException {
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        git(seed, "tag", "-a", "v1", "-m", "one");
        git(seed, "push", "--quiet", upstream.toString(), "v1");
        final GitGate gate = counted(upstream, own);
        // A task's branch and a tag on work no branch holds stay out, and are no difference.
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/porelo/task-1");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/bugfix/porelo/t");
        assertThat(gate.refresh()).isEmpty();
        asked.clear();
        git(seed, "commit", "--quiet", "--allow-empty", "-m", "on no branch");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/tags/loose");

        assertThat(gate.refresh()).isEmpty();

        assertThat(asked).as("the connections of one refresh").containsExactly("ls-remote");
        assertThat(gate.behind(at(mirror, "refs/heads/main")).commits())
                .as("the main branch is known to be the newest")
                .isZero();
    }

    // Harm: a task reads or starts from a state its repository left behind.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whatChangedAtTheUpstreamArrives(final boolean own) throws IOException {
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/gone");
        final GitGate gate = counted(upstream, own);

        git(seed, "commit", "--quiet", "--allow-empty", "-m", "moved");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/main");
        assertThat(gate.refresh()).isEmpty();
        assertThat(at(mirror, "refs/heads/main"))
                .as("a branch that moved")
                .isEqualTo(at(upstream, "refs/heads/main"));

        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/new");
        assertThat(gate.refresh()).isEmpty();
        assertThat(gate.branches()).as("a new branch").containsKeys("main", "gone", "new");

        git(seed, "push", "--quiet", upstream.toString(), ":refs/heads/gone");
        assertThat(gate.refresh()).isEmpty();
        assertThat(gate.branches()).as("a branch deleted").containsOnlyKeys("main", "new");

        git(upstream, "symbolic-ref", "HEAD", "refs/heads/new");
        assertThat(gate.refresh()).isEmpty();
        assertThat(git(mirror, "symbolic-ref", "HEAD").standardOutput().strip())
                .as("another main branch")
                .isEqualTo("refs/heads/new");
    }

    // Harm: a tag missing for good, or fetched for at every start.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aNewTagOnWorkTheMirrorHoldsArrivesOnce(final boolean own) throws IOException {
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        git(seed, "commit", "--quiet", "--allow-empty", "-m", "on a branch that goes");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/gone");
        final GitGate gate = counted(upstream, own);
        git(seed, "tag", "-a", "kept", "-m", "kept");
        git(seed, "push", "--quiet", upstream.toString(), "kept", ":refs/heads/gone");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD~1:refs/tags/light");

        assertThat(gate.refresh()).isEmpty();
        assertThat(at(mirror, "refs/tags/kept")).isEqualTo(at(upstream, "refs/tags/kept"));
        assertThat(at(mirror, "refs/tags/light")).isEqualTo(at(upstream, "refs/tags/light"));

        asked.clear();
        assertThat(gate.refresh()).isEmpty();
        assertThat(asked).as("the next refresh").containsExactly("ls-remote");

        // With no branch changed, nothing but the tag itself asks for a fetch.
        git(seed, "push", "--quiet", upstream.toString(), "HEAD~1:refs/tags/later");
        assertThat(gate.refresh()).isEmpty();
        assertThat(at(mirror, "refs/tags/later")).isEqualTo(at(upstream, "refs/tags/later"));
    }

    // Harm: half an answer taken for the whole drops branches that are still there.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anAnswerThatIsCutOffOrDoesNotReadPrunesNothing(final boolean own) throws IOException {
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/feature");
        final CommandRunner git = withGitConfig(Path.of("/dev/null"));
        final boolean[] cut = {true};
        final GitGate gate =
                counted(
                        upstream,
                        own,
                        command -> {
                            final CommandResult whole = git.run(command);
                            if (!command.arguments().contains("refs/heads/*")) {
                                return whole;
                            }
                            final String main =
                                    whole.standardOutput()
                                            .lines()
                                            .filter(line -> line.endsWith("\trefs/heads/main"))
                                            .findFirst()
                                            .orElseThrow();
                            return new CommandResult(
                                    command,
                                    0,
                                    (cut[0] ? "" : "no ref at all\n") + main + "\n",
                                    "",
                                    cut[0]);
                        });
        git(seed, "commit", "--quiet", "--allow-empty", "-m", "moved");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/main");

        for (final boolean each : new boolean[] {true, false}) {
            cut[0] = each;
            assertThat(gate.refresh()).isEmpty();
            assertThat(gate.branches()).as("cut: %s", each).containsOnlyKeys("main", "feature");
            assertThat(at(mirror, "refs/heads/main")).isEqualTo(at(upstream, "refs/heads/main"));
        }
    }

    // Harm: a list of branches cut off drops the ones it does not name.
    @Test
    void underAProjectsSchemeAListOfBranchesThatIsCutOffKeepsEveryBranch() throws IOException {
        final Path upstream = upstreamWithMain();
        git(
                root.resolve("seed"),
                "push",
                "--quiet",
                upstream.toString(),
                "HEAD:refs/heads/feature");
        final CommandRunner git = withGitConfig(Path.of("/dev/null"));
        final GitGate gate =
                counted(
                        upstream,
                        true,
                        command ->
                                command.arguments().contains("ls-remote")
                                        ? new CommandResult(command, 0, "", "", true)
                                        : git.run(command));

        assertThat(gate.refresh()).as("it is said").isNotEmpty();
        assertThat(gate.branches()).containsOnlyKeys("main", "feature");
    }

    // Harm: one refresh prunes the branch another one has just fetched.
    @Test
    void aRefreshAsksFetchesAndPrunesUnderItsLock() throws IOException {
        final Path upstream = upstreamWithMain();
        final boolean[] held = {false};
        final CommandRunner git = withGitConfig(Path.of("/dev/null"));
        final List<String> outside = new java.util.ArrayList<>();
        final GitGate gate =
                counted(
                        upstream,
                        false,
                        command -> {
                            if (!held[0]) {
                                outside.add(String.join(" ", command.arguments()));
                            }
                            return git.run(command);
                        });
        gate.lockingRefreshes(
                (lock, locked) -> {
                    held[0] = true;
                    try {
                        locked.run();
                    } finally {
                        held[0] = false;
                    }
                });
        outside.clear();
        git(root.resolve("seed"), "push", "--quiet", upstream.toString(), "HEAD:refs/heads/x");

        assertThat(gate.refresh()).isEmpty();

        assertThat(asked).containsExactly("ls-remote", "fetch");
        assertThat(outside).as("git run without the lock").isEmpty();
    }

    @Test
    void aReaderOfTheNewestIsToldWhenTheUpstreamCouldNotBeAsked() throws IOException {
        final Path upstream = upstreamWithMain();
        final GitGate gate = counted(upstream, false);
        Files.move(upstream, root.resolve("away.git"));

        assertThatThrownBy(gate::refreshOrFail)
                .as("the mirror still holds an older copy")
                .isInstanceOf(GateException.class);
        assertThat(gate.branches()).as("which an ordinary task starts from").containsKey("main");
    }

    // Harm: a reader is given a branch that is the upstream's main no more.
    @Test
    void aReaderOfTheNewestIsToldWhenTheUpstreamDidNotSayItsMain() throws IOException {
        final Path upstream = upstreamWithMain();
        final CommandRunner git = withGitConfig(Path.of("/dev/null"));
        final GitGate gate =
                counted(
                        upstream,
                        false,
                        command -> {
                            if (!command.arguments().contains("ls-remote")) {
                                return git.run(command);
                            }
                            return command.arguments().contains("refs/heads/*")
                                    ? new CommandResult(command, 0, "", "", true)
                                    : new CommandResult(command, 128, "", "gone", false);
                        });

        assertThatThrownBy(gate::refreshOrFail).isInstanceOf(GateException.class);
        assertThat(asked)
                .as("it fetched before")
                .containsExactly("ls-remote", "fetch", "ls-remote");
        assertThat(gate.refresh()).as("an ordinary task goes on with what it fetched").isEmpty();
    }

    // Harm: a tag is missing at every start of a mirror that holds many old ones.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aNewTagArrivesThoughTheMirrorsOwnTagsAreTooManyToList(final boolean own)
            throws IOException {
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/tags/old");
        final CommandRunner git = withGitConfig(Path.of("/dev/null"));
        final GitGate gate =
                counted(
                        upstream,
                        own,
                        command ->
                                command.arguments().contains("refs/tags/")
                                        ? new CommandResult(command, 0, "", "", true)
                                        : git.run(command));
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/tags/new");

        assertThat(gate.refresh()).isEmpty();

        assertThat(at(mirror, "refs/tags/new")).isEqualTo(at(upstream, "refs/tags/new"));
        asked.clear();
        assertThat(gate.refresh()).isEmpty();
        assertThat(asked).as("the next refresh").containsExactly("ls-remote");
    }

    // Harm: half an answer about the mirror's tags reads as nothing needed.
    @Test
    void anAnswerAboutTheMirrorsTagsThatIsCutOffFailsTheRefresh() throws IOException {
        final Path upstream = upstreamWithMain();
        final CommandRunner git = withGitConfig(Path.of("/dev/null"));
        final GitGate gate =
                counted(
                        upstream,
                        false,
                        command ->
                                command.arguments().contains("cat-file")
                                        ? new CommandResult(command, 0, "", "", true)
                                        : git.run(command));
        git(root.resolve("seed"), "push", "--quiet", upstream.toString(), "HEAD:refs/tags/new");

        assertThatThrownBy(gate::refreshOrFail).isInstanceOf(GateException.class);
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
        byDefault.initialize(Runnable::run);
        final MirrorRepository byOwn =
                repositoryOf(root.resolve("b.git"), upstream.toString(), own, leases);
        byOwn.initialize(Runnable::run);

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
        original.initialize(Runnable::run);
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

    /** A host that accepts a connection and never says a word. */
    private static java.net.ServerSocket silentHost() throws IOException {
        return new java.net.ServerSocket(0, 10, java.net.InetAddress.getLoopbackAddress());
    }

    private static String repositoryAt(final java.net.ServerSocket host) {
        return "http://127.0.0.1:" + host.getLocalPort() + "/acme/repo.git";
    }

    /** The mirror at an address, whose host may take a second for its first answer. */
    private MirrorRepository impatient(final String upstream, final CommandRunner git) {
        return new MirrorRepository(
                new MirrorAccess(git, mirror, () -> java.time.Duration.ofSeconds(1)),
                GateMode.ONLINE,
                upstream,
                upstream,
                () -> GitCredentials.NONE,
                () -> org.fuin.porelo.core.project.BranchScheme.DEFAULT,
                () -> null);
    }

    // Harm: one silent host holds a start for the ten minutes any program may take.
    @Test
    @org.junit.jupiter.api.Timeout(30)
    void aHostThatNeverAnswersIsLeftAtTheLimitAndTheMirrorKeepsWhatItHeld() throws IOException {
        final CommandRunner git = withGitConfig(Path.of("/dev/null"));
        impatient(upstreamWithMain().toString(), git).initialize(Runnable::run);
        final String before = at(mirror, "refs/heads/main");
        try (java.net.ServerSocket host = silentHost()) {
            final MirrorRepository silent = impatient(repositoryAt(host), git);

            assertThat(silent.refresh())
                    .contains("starts from what it holds")
                    .contains("did not answer within 1 s");
            assertThatThrownBy(silent::refreshOrFail)
                    .as("a caller still tells a silent host from one that refuses")
                    .hasCauseInstanceOf(org.fuin.porelo.core.process.CommandException.class);
            assertThat(silent.taken("porelo/task-1", false))
                    .as("whether a branch is free there")
                    .contains("did not answer within 1 s");
        }
        assertThat(at(mirror, "refs/heads/main")).isEqualTo(before);
    }

    // Harm: a first copy waits for a silent host, and every other first copy waits behind it.
    @Test
    @org.junit.jupiter.api.Timeout(30)
    void aFirstCopyOfASilentHostTakesNoTurnAndLeavesNothing() throws IOException {
        mirror = root.resolve("gates").resolve("mirror.git");
        final java.util.concurrent.atomic.AtomicInteger turns =
                new java.util.concurrent.atomic.AtomicInteger();
        try (java.net.ServerSocket host = silentHost()) {
            assertThatThrownBy(
                            () ->
                                    impatient(
                                                    repositoryAt(host),
                                                    withGitConfig(Path.of("/dev/null")))
                                            .initialize(
                                                    copy -> {
                                                        turns.incrementAndGet();
                                                        copy.run();
                                                    }))
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("did not answer within 1 s");
        }
        assertThat(turns).as("copies that took their turn").hasValue(0);
        assertThat(entries(mirror.getParent())).as("what is left beside the mirror").isEmpty();
    }

    // Harm: a large repository on a slow line can never be copied or brought up to date.
    @Test
    @org.junit.jupiter.api.Timeout(60)
    void aCopyAndAFetchThatTakeLongerThanTheLimitAreNotCut() throws IOException {
        final Path upstream = upstreamWithMain();
        final CommandRunner git = withGitConfig(Path.of("/dev/null"));
        final CommandRunner slow =
                command -> {
                    if (!command.arguments().contains("clone")
                            && !command.arguments().contains("fetch")) {
                        return git.run(command);
                    }
                    final List<String> words =
                            new java.util.ArrayList<>(
                                    List.of("sh", "-c", "sleep 2; exec \"$@\"", "sh"));
                    words.addAll(command.arguments());
                    return git.run(command.withArguments(words));
                };
        final MirrorRepository copied = impatient(upstream.toString(), slow);

        copied.initialize(Runnable::run);

        final Path seed = root.resolve("seed");
        git(seed, "commit", "--quiet", "--allow-empty", "-m", "moved");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/main");
        assertThat(copied.refresh()).isEmpty();
        assertThat(at(mirror, "refs/heads/main")).isEqualTo(at(upstream, "refs/heads/main"));
    }

    // Harm: a start waits for the same silent host twice, once to check it and once to refresh.
    @Test
    void aHostThatWasJustWaitedForIsNotAskedAgain() throws IOException {
        final GitGate gate = counted(upstreamWithMain(), false);

        gate.leftUnanswered(java.time.Duration.ofSeconds(30));

        assertThat(gate.refresh())
                .contains("starts from what it holds")
                .contains("did not answer within 30 s");
        assertThat(gate.taken("porelo/task-1")).contains("did not answer within 30 s");
        assertThat(asked).as("questions put to the host").isEmpty();
    }
}
