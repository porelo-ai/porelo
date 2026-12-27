package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.signing.SigningShim;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link TaskWorkspace}. */
class TaskWorkspaceTest {

    private final ProcessCommandRunner runner = new ProcessCommandRunner();

    private String git(Path directory, String... arguments) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "git",
                                "-c",
                                "user.name=T",
                                "-c",
                                "user.email=t@example.com",
                                "-c",
                                "init.defaultBranch=main"));
        all.addAll(List.of(arguments));
        return runner.runOrFail(
                        new Command(
                                all,
                                directory,
                                Map.of("GIT_TERMINAL_PROMPT", "0", "LC_ALL", "C"),
                                null))
                .standardOutput()
                .strip();
    }

    /** A repository with one commit on the given branch, and a mirror of it. */
    private Path seededMirror(Path root, String branch) throws IOException {
        final Path source = Files.createDirectories(root.resolve("source"));
        git(source, "init", "-q", "-b", branch, ".");
        Files.writeString(source.resolve("README.md"), "the project\n");
        Files.createDirectories(source.resolve("src"));
        Files.writeString(source.resolve("src/Main.java"), "class Main {}\n");
        git(source, "add", "-A");
        git(source, "commit", "-q", "-m", "initial");
        final Path mirror = root.resolve("mirror.git");
        git(root, "clone", "-q", "--mirror", source.toString(), mirror.toString());
        return mirror;
    }

    /** Runs the workspace script the way the container does, with the mirror as the remote. */
    private void runCloneScript(Path workspace, Path mirror, String taskRef) {
        final String script =
                TaskWorkspace.cloneScript()
                        .replace("cd " + TaskWorkspace.MOUNT + ";", "cd " + workspace + ";");
        runner.runOrFail(
                new Command(
                        List.of("sh", "-c", script),
                        workspace,
                        Map.of(
                                "PORELO_REMOTE_URL",
                                mirror.toString(),
                                "PORELO_TASK_REF",
                                taskRef,
                                "GIT_TERMINAL_PROMPT",
                                "0"),
                        null));
    }

    @Test
    void theRescueCommitIsPorelosOwnAndRunsNoHook() {
        // Porelo's own commit: neither Porelo's commit hook, which would run the agent's trailer
        // command, nor a hook the agent's repository names may run for it.
        assertThat(TaskWorkspace.pushCommand().get(2))
                .contains(
                        "-c core.fsmonitor=false add -A; git --git-dir=/workspace/.git"
                                + " --work-tree=/workspace -c core.hooksPath=/dev/null -c"
                                + " core.fsmonitor=false commit --no-verify -q -m"
                                + " \"agent: uncommitted work\"")
                .doesNotContain("&& git commit ")
                .as("a failed add ends the script, which an && list under set -e does not")
                .doesNotContain("add -A &&");
    }

    /** Runs the rescue push the way the container does, in the given workspace. */
    private org.fuin.porelo.core.process.CommandResult rescue(Path workspace, Path mirror) {
        final String script =
                TaskWorkspace.pushCommand()
                        .get(2)
                        .replace(TaskWorkspace.MOUNT, workspace.toString());
        return runner.run(
                new Command(
                        List.of("sh", "-c", script),
                        workspace,
                        Map.of(
                                "PORELO_REMOTE_URL",
                                mirror.toString(),
                                "PORELO_TASK_REF",
                                "refs/porelo/rescued/t",
                                "GIT_TERMINAL_PROMPT",
                                "0",
                                "GIT_AUTHOR_NAME",
                                "T",
                                "GIT_AUTHOR_EMAIL",
                                "t@example.com",
                                "GIT_COMMITTER_NAME",
                                "T",
                                "GIT_COMMITTER_EMAIL",
                                "t@example.com"),
                        null));
    }

    private Path workspaceOf(Path root, Path mirror) throws IOException {
        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        final String script =
                TaskWorkspace.cloneScript()
                        .replace("cd " + TaskWorkspace.MOUNT + ";", "cd " + workspace + ";");
        runner.runOrFail(
                new Command(
                        List.of("sh", "-c", script),
                        workspace,
                        Map.of(
                                "PORELO_REMOTE_URL",
                                mirror.toString(),
                                "PORELO_TASK_REF",
                                "refs/porelo/incoming/t",
                                "GIT_TERMINAL_PROMPT",
                                "0"),
                        null));
        Files.writeString(workspace.resolve("new.txt"), "left behind\n");
        return workspace;
    }

    @Test
    void theRescuePushRunsNoHookTheAgentPlanted(@TempDir Path root) throws IOException {
        // A pre-push hook, an fsmonitor or any other helper the agent's repository names runs as
        // the agent, but Porelo's own push must not be left to what it names.
        final Path mirror = seededMirror(root, "main");
        final Path workspace = workspaceOf(root, mirror);
        final Path marker = root.resolve("hook-ran");
        final Path hook = workspace.resolve(".git/hooks/pre-push");
        Files.writeString(hook, "#!/bin/sh\necho ran > " + marker + "\nexit 0\n");
        hook.toFile().setExecutable(true);
        git(workspace, "config", "core.fsmonitor", "echo ran >> " + marker);

        assertThat(rescue(workspace, mirror).exitCode()).isZero();

        assertThat(marker).as("the agent's hook and fsmonitor").doesNotExist();
        assertThat(git(mirror, "rev-parse", "--verify", "refs/porelo/rescued/t"))
                .as("the work is in the mirror")
                .isNotEmpty();
    }

    @Test
    void aPushTheAgentsConfigurationRedirectsSucceedsWithoutReachingTheMirror(@TempDir Path root)
            throws IOException {
        // Why the rescue asks the mirror and does not trust this exit status: the agent's own
        // url rewrite applies to any address, the one Porelo names included.
        final Path mirror = seededMirror(root, "main");
        final Path elsewhere = root.resolve("elsewhere.git");
        git(root, "init", "-q", "--bare", elsewhere.toString());
        final Path workspace = workspaceOf(root, mirror);
        git(workspace, "config", "url." + elsewhere + ".pushInsteadOf", mirror.toString());

        assertThat(rescue(workspace, mirror).exitCode()).as("the push's own answer").isZero();

        assertThat(git(elsewhere, "for-each-ref", "refs/porelo/rescued/t"))
                .as("it went to the agent's repository")
                .isNotEmpty();
        assertThat(git(mirror, "for-each-ref", "refs/porelo/rescued/t"))
                .as("and never reached the mirror")
                .isEmpty();
    }

    @Test
    void aFailedAddEndsTheRescueNonZeroAndPushesNothing(@TempDir Path root) throws IOException {
        // A stale index.lock, or a clean filter the agent made fail: the old HEAD must not be
        // pushed and reported as the work.
        final Path mirror = seededMirror(root, "main");
        final Path workspace = workspaceOf(root, mirror);
        Files.writeString(workspace.resolve(".git/index.lock"), "");

        final var result = rescue(workspace, mirror);

        assertThat(result.exitCode()).as("the rescue's own answer").isNotZero();
        assertThat(git(mirror, "for-each-ref", "refs/porelo/rescued/t")).isEmpty();
    }

    @Test
    void aFailedStatusEndsTheRescueNonZero(@TempDir Path root) throws IOException {
        final Path mirror = seededMirror(root, "main");
        final Path workspace = workspaceOf(root, mirror);
        Files.writeString(workspace.resolve(".git/index"), "not an index");

        assertThat(rescue(workspace, mirror).exitCode()).isNotZero();
        assertThat(git(mirror, "for-each-ref", "refs/porelo/rescued/t")).isEmpty();
    }

    @Test
    void theRescueSaysWhichCommitItPushed(@TempDir Path root) throws IOException {
        final Path mirror = seededMirror(root, "main");
        final Path workspace = workspaceOf(root, mirror);

        final var result = rescue(workspace, mirror);

        assertThat(result.exitCode()).isZero();
        assertThat(result.trimmedOutput().lines().reduce((x, y) -> y).orElse(""))
                .isEqualTo(git(workspace, "rev-parse", "HEAD"))
                .isEqualTo(git(mirror, "rev-parse", "refs/porelo/rescued/t^{commit}"));
    }

    @Test
    void filesTheAgentsConfigurationHidesAreCommittedToo(@TempDir Path root) throws IOException {
        final Path mirror = seededMirror(root, "main");
        final Path workspace = workspaceOf(root, mirror);
        git(workspace, "config", "status.showUntrackedFiles", "no");

        assertThat(rescue(workspace, mirror).exitCode()).isZero();

        assertThat(git(mirror, "ls-tree", "-r", "--name-only", "refs/porelo/rescued/t"))
                .contains("new.txt");
    }

    @Test
    void aWorkTreeTheAgentsConfigurationMovesDoesNotHideTheWork(@TempDir Path root)
            throws IOException {
        final Path mirror = seededMirror(root, "main");
        final Path workspace = workspaceOf(root, mirror);
        git(
                workspace,
                "config",
                "core.worktree",
                Files.createDirectories(root.resolve("empty")).toString());

        final var result = rescue(workspace, mirror);

        assertThat(result.exitCode()).as(result.standardError()).isZero();
        assertThat(git(mirror, "ls-tree", "-r", "--name-only", "refs/porelo/rescued/t"))
                .as("the work of the workspace itself, not of the directory the config names")
                .contains("new.txt")
                .contains("README.md");
    }

    @Test
    void aTrackedFileMarkedAssumeUnchangedStopsTheRescueWithAMessageOfItsOwn(@TempDir Path root)
            throws IOException {
        final Path mirror = seededMirror(root, "main");
        final Path workspace = workspaceOf(root, mirror);
        git(workspace, "update-index", "--assume-unchanged", "README.md");
        Files.writeString(workspace.resolve("README.md"), "edited and hidden\n");

        final var result = rescue(workspace, mirror);

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.standardError()).contains("assume-unchanged or skip-worktree");
        assertThat(git(mirror, "for-each-ref", "refs/porelo/rescued/t")).isEmpty();
    }

    @Test
    void theRescueNamesWhyItCouldNotCommitOrLeftTheWorkspaceDirty() {
        assertThat(TaskWorkspace.pushCommand().get(2))
                .contains("nothing could be committed")
                .contains("the work was committed but the workspace is still not clean");
    }

    @Test
    void theRescuePushNamesTheGatesAddressAndRunsNoHookOrMonitor() {
        assertThat(TaskWorkspace.pushCommand().get(2))
                .contains(
                        "git --git-dir=/workspace/.git --work-tree=/workspace -c core.hooksPath=/dev/null"
                                + " -c core.fsmonitor=false push -q \"$PORELO_REMOTE_URL\" HEAD:\"$PORELO_TASK_REF\"")
                .doesNotContain("push -q porelo");
    }

    @Test
    void aReviewersWorkspaceChecksOutItsPinnedStateAndHasNoPushUrl(@TempDir Path root)
            throws IOException {
        final Path mirror = seededMirror(root, "main");
        final String pinned = git(mirror, "rev-parse", "main");
        git(mirror, "update-ref", "refs/porelo/pinned/reviewer", pinned);
        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        final String script =
                TaskWorkspace.cloneScript()
                        .replace("cd " + TaskWorkspace.MOUNT + ";", "cd " + workspace + ";");
        runner.runOrFail(
                new Command(
                        List.of("sh", "-c", script),
                        workspace,
                        Map.of(
                                "PORELO_REMOTE_URL",
                                mirror.toString(),
                                "PORELO_TASK_REF",
                                "",
                                "PORELO_PINNED_REF",
                                "refs/porelo/pinned/reviewer",
                                "GIT_TERMINAL_PROMPT",
                                "0"),
                        null));

        assertThat(git(workspace, "rev-parse", "HEAD"))
                .as("the reviewer's workspace is at its pinned state")
                .isEqualTo(pinned);
        assertThat(git(workspace, "config", "remote.porelo.pushurl"))
                .as("porelo's push URL")
                .isEqualTo(TaskWorkspace.NO_PUSH);
        assertThat(git(workspace, "config", "remote.origin.pushurl"))
                .as("origin's push URL")
                .isEqualTo(TaskWorkspace.NO_PUSH);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> git(workspace, "push", "porelo", "HEAD:refs/heads/main"))
                .as("a push from the reviewer's workspace")
                .isInstanceOf(RuntimeException.class);
    }

    // Harm: the next run at a pull request that moved resets the branch, and the work is gone.
    @Test
    void aWorkspaceThatMayChangeThePinnedWorkStandsOnItsOwnBranchAndKeepsItsWork(@TempDir Path root)
            throws IOException {
        final Path mirror = seededMirror(root, "main");
        final Path source = root.resolve("source");
        git(source, "push", "-q", mirror.toString(), "HEAD:refs/porelo/pinned/pinned");
        final String first = git(source, "rev-parse", "HEAD");
        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        atPinnedWork(workspace, root.resolve("not-pinned-yet.git"), TaskWorkspace.cloneScript());

        atPinnedWork(workspace, mirror, TaskWorkspace.cloneScript());
        atPinnedWork(workspace, mirror, TaskWorkspace.pinnedHeadCommand().getLast());

        assertThat(git(workspace, "branch", "--show-current")).isEqualTo("porelo/pinned");
        assertThat(git(workspace, "rev-parse", "HEAD")).isEqualTo(first);
        assertThat(unhanded(workspace)).as("what it starts from is not its own").isEmpty();

        final String second = moved(source, mirror, "the pull request goes on");
        atPinnedWork(workspace, mirror, TaskWorkspace.pinnedHeadCommand().getLast());
        assertThat(git(workspace, "rev-parse", "HEAD"))
                .as("nothing of its own is on it: it follows the pull request")
                .isEqualTo(second);

        git(workspace, "config", "user.name", "Agent");
        git(workspace, "config", "user.email", "agent@localhost");
        git(workspace, "commit", "-q", "--allow-empty", "-m", "the task's work");
        final String own = git(workspace, "rev-parse", "HEAD");
        assertThat(unhanded(workspace)).as("its own work, not handed in").contains("task's work");
        final String third = moved(source, mirror, "and on");
        atPinnedWork(workspace, mirror, TaskWorkspace.cloneScript());
        atPinnedWork(workspace, mirror, TaskWorkspace.pinnedHeadCommand().getLast());

        assertThat(git(workspace, "rev-parse", "HEAD")).as("its work stays").isEqualTo(own);
        assertThat(unhanded(workspace)).as("and still counts").contains("task's work");
        assertThat(git(workspace, "rev-parse", "refs/remotes/porelo/pinned"))
                .as("the new head is there to be merged")
                .isEqualTo(third);

        git(workspace, "push", "-q");
        assertThat(git(mirror, "rev-parse", "refs/porelo/incoming/pinned"))
                .as("a bare push hands the work in")
                .isEqualTo(own);
        assertThat(unhanded(workspace)).isEmpty();
    }

    private String moved(final Path source, final Path mirror, final String subject) {
        git(source, "commit", "-q", "--allow-empty", "-m", subject);
        git(source, "push", "-q", mirror.toString(), "HEAD:refs/porelo/pinned/pinned");
        return git(source, "rev-parse", "HEAD");
    }

    private String unhanded(final Path workspace) {
        return git(workspace, "log", "--format=%s", "--branches", "--not", "--remotes");
    }

    private void atPinnedWork(final Path workspace, final Path remote, final String script) {
        runner.runOrFail(
                new Command(
                        List.of(
                                "sh",
                                "-c",
                                script.replace(
                                        "cd " + TaskWorkspace.MOUNT + ";",
                                        "cd "
                                                + workspace
                                                + "; [ ! -d .git ] || git remote set-url porelo "
                                                + remote
                                                + ";")),
                        workspace,
                        Map.of(
                                "PORELO_REMOTE_URL",
                                remote.toString(),
                                "PORELO_TASK_REF",
                                "refs/porelo/incoming/pinned",
                                "PORELO_PINNED_REF",
                                "refs/porelo/pinned/pinned",
                                "GIT_TERMINAL_PROMPT",
                                "0"),
                        null));
    }

    @Test
    void aReadersWorkspaceFetchesWhereTheTasksItReadsLandedUnderOrigin(@TempDir Path root)
            throws IOException {
        // A reader polled git ls-remote for half an hour for a branch it could not reach.
        final Path mirror = seededMirror(root, "main");
        final String landed = git(mirror, "rev-parse", "main");
        git(mirror, "update-ref", "refs/porelo/landed/foo-1/porelo/foo-1", landed);
        final Path workspace = Files.createDirectories(root.resolve("workspace"));

        runCloneScript(workspace, mirror, "refs/porelo/incoming/reader");
        runCloneScript(workspace, mirror, "refs/porelo/incoming/reader");

        assertThat(git(workspace, "rev-parse", "refs/remotes/origin/landed/foo-1/porelo/foo-1"))
                .as("git fetch brings the work under a name the order can use")
                .isEqualTo(landed);
        assertThat(git(workspace, "config", "--get-all", "remote.origin.fetch").lines())
                .as("set once, beside origin's own branches, however often the task starts")
                .containsOnlyOnce(
                        "+refs/heads/*:refs/remotes/origin/*",
                        "+refs/porelo/landed/*:refs/remotes/origin/landed/*");
    }

    @Test
    void theGateIsAlsoTheWorkspacesOriginAndAPushThereGoesToTheTasksRef(@TempDir Path root)
            throws IOException {
        // Agent Pi on porelo-move-3 had no origin, and checked against porelo/main instead.
        final Path mirror = seededMirror(root, "main");
        final Path workspace = Files.createDirectories(root.resolve("workspace"));

        runCloneScript(workspace, mirror, "refs/porelo/incoming/fix");

        assertThat(git(workspace, "remote", "get-url", "origin")).isEqualTo(mirror.toString());
        assertThat(git(workspace, "rev-parse", "origin/main"))
                .as("origin/main is there for every check that names it")
                .isEqualTo(git(workspace, "rev-parse", "porelo/main"));
        assertThat(git(workspace, "config", "remote.origin.push"))
                .as("a push to origin goes where a push to porelo goes")
                .isEqualTo("HEAD:refs/porelo/incoming/fix");
        assertThat(git(workspace, "config", "remote.pushDefault")).isEqualTo("porelo");
    }

    // The origin's reading: work pushed to origin still counted as unpushed, and held the task's
    // removal; an origin the agent had pointed elsewhere was kept.
    @Test
    void aPushToOriginIsHandedInAsOneToPoreloAndOriginIsAlwaysTheGate(@TempDir Path root)
            throws IOException {
        final Path mirror = seededMirror(root, "main");
        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        runCloneScript(workspace, mirror, "refs/porelo/incoming/fix");
        git(workspace, "remote", "set-url", "origin", root.resolve("elsewhere.git").toString());
        runCloneScript(workspace, mirror, "refs/porelo/incoming/fix");
        assertThat(git(workspace, "remote", "get-url", "origin")).isEqualTo(mirror.toString());
        Files.writeString(workspace.resolve("work.txt"), "work\n");
        git(workspace, "add", "work.txt");
        git(workspace, "commit", "-q", "-m", "work");

        git(workspace, "push", "-q", "origin");

        assertThat(git(workspace, "log", "--oneline", "--branches", "--not", "--remotes"))
                .as("handed in, as UnhandedWork counts it")
                .isEmpty();
        assertThat(git(workspace, "config", "checkout.defaultRemote"))
                .as("a branch both remotes have is checked out from the gate's name")
                .isEqualTo("porelo");
    }

    @Test
    void aTaskOnLandedWorkStartsFromItsBaseAndSaysWhichCommit(@TempDir Path root)
            throws IOException {
        final Path mirror = seededMirror(root, "main");
        final Path source = root.resolve("source");
        git(source, "commit", "-q", "--allow-empty", "-m", "the earlier task's work");
        final String landed = git(source, "rev-parse", "HEAD");
        git(source, "push", "-q", mirror.toString(), "HEAD:refs/porelo/base/fix");
        final Path workspace = Files.createDirectories(root.resolve("workspace"));

        final var made = landedClone(workspace, mirror, "refs/porelo/base/fix");

        assertThat(made.successful()).as(made.standardError()).isTrue();
        assertThat(git(workspace, "rev-parse", "HEAD")).isEqualTo(landed);
        assertThat(TaskWorkspace.startedFrom(made.standardOutput())).isEqualTo(landed);
        assertThat(git(workspace, "branch", "--show-current"))
                .as("named after the branch the work landed on")
                .isEqualTo("porelo/earlier");
        git(workspace, "commit", "-q", "--allow-empty", "-m", "work");
        final var again = landedClone(workspace, mirror, "refs/porelo/base/fix");
        assertThat(git(workspace, "log", "-1", "--format=%s"))
                .as("a resume keeps the task's own work")
                .isEqualTo("work");
        assertThat(TaskWorkspace.startedFrom(again.standardOutput()))
                .as("and starts from nothing anew")
                .isNull();
    }

    @Test
    void aBaseTheGateDoesNotShowFailsTheStartInsteadOfTakingMain(@TempDir Path root)
            throws IOException {
        final Path mirror = seededMirror(root, "main");
        final Path workspace = Files.createDirectories(root.resolve("workspace"));

        final var refused = landedClone(workspace, mirror, "refs/porelo/base/gone");

        assertThat(refused.exitCode()).isEqualTo(65);
        assertThat(refused.standardError()).contains("starting commit unavailable");
        assertThat(workspace.resolve("README.md")).doesNotExist();
    }

    private org.fuin.porelo.core.process.CommandResult landedClone(
            final Path workspace, final Path mirror, final String base) {
        return runner.run(
                new Command(
                        List.of(
                                "sh",
                                "-c",
                                TaskWorkspace.cloneScript()
                                        .replace(
                                                "cd " + TaskWorkspace.MOUNT + ";",
                                                "cd " + workspace + ";")),
                        workspace,
                        Map.of(
                                "PORELO_REMOTE_URL",
                                mirror.toString(),
                                "PORELO_TASK_REF",
                                "refs/porelo/incoming/fix",
                                "PORELO_BASE_BRANCH",
                                "porelo/earlier",
                                "PORELO_BASE_REF",
                                base,
                                "GIT_CONFIG_GLOBAL",
                                "/dev/null"),
                        null));
    }

    @Test
    void aNamedStartingBranchDoesNotSilentlyCheckOutTheDefaultBranch(@TempDir Path root)
            throws IOException {
        // Starting on the wrong branch makes the agent change the wrong line of development.
        final Path mirror = seededMirror(root, "main");
        final Path source = root.resolve("source");
        git(source, "checkout", "-q", "-b", "develop");
        Files.writeString(source.resolve("development.txt"), "only on develop\n");
        git(source, "add", "-A");
        git(source, "commit", "-q", "-m", "development");
        git(mirror, "fetch", "-q", source.toString(), "develop:develop");
        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        final String script =
                TaskWorkspace.cloneScript()
                        .replace("cd " + TaskWorkspace.MOUNT + ";", "cd " + workspace + ";");
        runner.runOrFail(
                new Command(
                        List.of("sh", "-c", script),
                        workspace,
                        Map.of(
                                "PORELO_REMOTE_URL",
                                mirror.toString(),
                                "PORELO_TASK_REF",
                                "refs/porelo/incoming/fix",
                                "PORELO_BASE_BRANCH",
                                "develop",
                                "GIT_CONFIG_GLOBAL",
                                "/dev/null"),
                        null));
        assertThat(git(workspace, "branch", "--show-current"))
                .as("the workspace uses the branch the person chose")
                .isEqualTo("develop");
        assertThat(workspace.resolve("development.txt"))
                .as("the agent receives the development branch's files")
                .hasContent("only on develop\n");
    }

    /** Starts a server that records the Authorization header of each request and answers 404. */
    private static com.sun.net.httpserver.HttpServer recording(List<String> seen)
            throws IOException {
        final com.sun.net.httpserver.HttpServer server =
                com.sun.net.httpserver.HttpServer.create(
                        new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/",
                exchange -> {
                    final String authorization =
                            exchange.getRequestHeaders().getFirst("Authorization");
                    seen.add(authorization == null ? "none" : authorization);
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                });
        server.start();
        return server;
    }

    @Test
    void theGatesCredentialGoesToTheGateAndToNoOtherHostGitReaches() throws Exception {

        // An unscoped header went with every request git made, so a task fetching a dependency
        // from a declared forge handed that forge the gate's token.
        final List<String> atGate = new java.util.concurrent.CopyOnWriteArrayList<>();
        final List<String> elsewhere = new java.util.concurrent.CopyOnWriteArrayList<>();
        final com.sun.net.httpserver.HttpServer gate = recording(atGate);
        final com.sun.net.httpserver.HttpServer other = recording(elsewhere);
        try {
            final String gateUrl = "http://127.0.0.1:" + gate.getAddress().getPort() + "/";
            final Map<String, String> environment =
                    new java.util.HashMap<>(
                            TaskWorkspace.gateCredential(gateUrl, "the-gate-token"));
            environment.put("GIT_CONFIG_GLOBAL", "/dev/null");
            environment.put("GIT_CONFIG_NOSYSTEM", "1");
            environment.put("GIT_TERMINAL_PROMPT", "0");
            for (final String url :
                    List.of(
                            gateUrl + "demo.git",
                            "http://127.0.0.1:" + other.getAddress().getPort() + "/demo.git")) {
                runner.run(
                        new Command(
                                List.of("git", "ls-remote", url),
                                Path.of(System.getProperty("java.io.tmpdir")),
                                environment,
                                null));
            }

            assertThat(atGate)
                    .as("what the gate was sent")
                    .isNotEmpty()
                    .allSatisfy(value -> assertThat(value).startsWith("Basic "));
            assertThat(elsewhere)
                    .as("what another host was sent")
                    .isNotEmpty()
                    .containsOnly("none");
        } finally {
            gate.stop(0);
            other.stop(0);
        }
    }

    @Test
    void aRemoteThatNeverAnswersIsGivenUpOnAndSaidRatherThanWaitedForSilently(@TempDir Path root)
            throws Exception {

        // An online task's remote over ssh, its port dropped: the fetch never ended, and the launch
        // waited with it.
        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        final String script =
                TaskWorkspace.cloneScript(2)
                        .replace("cd " + TaskWorkspace.MOUNT + ";", "cd " + workspace + ";");
        final ProcessBuilder builder =
                new ProcessBuilder("sh", "-c", script).redirectErrorStream(true);
        builder.environment().put("PORELO_REMOTE_URL", "ssh://git@forge.invalid/you/repo.git");
        builder.environment().put("GIT_SSH_COMMAND", "sleep 30; :");
        builder.environment().put("GIT_TERMINAL_PROMPT", "0");
        final long started = System.nanoTime();
        final Process process = builder.start();
        final boolean ended = process.waitFor(20, java.util.concurrent.TimeUnit.SECONDS);
        final String said =
                new String(
                        process.getInputStream().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
        process.destroyForcibly();

        assertThat(ended).as("the script gave up on the fetch").isTrue();
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - started))
                .isLessThan(java.time.Duration.ofSeconds(15));
        assertThat(said)
                .as("and said why, for the launch to report")
                .contains(TaskWorkspace.FETCH_FAILED + " 124");
        assertThat(TaskWorkspace.fetchProblem(said, TaskWorkspace.FETCH_SECONDS))
                .contains("did not answer within");
        assertThat(TaskWorkspace.fetchProblem("nothing of the kind\n", TaskWorkspace.FETCH_SECONDS))
                .isNull();
    }

    @Test
    void aReviewerIsNotSaidToStartWithoutItsRemoteBeforeItsRunIsPinned(@TempDir Path root)
            throws Exception {

        // Harm: every reviewer's start said its workspace started without its remote. Its gate
        // serves the pinned repository alone, made only after the workspace, so the first fetch
        // could not succeed; the pinned head is fetched after the pin.
        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        final String script =
                TaskWorkspace.cloneScript(10)
                        .replace("cd " + TaskWorkspace.MOUNT + ";", "cd " + workspace + ";");
        final ProcessBuilder builder =
                new ProcessBuilder("sh", "-c", script).redirectErrorStream(true);
        builder.environment()
                .put("PORELO_REMOTE_URL", root.resolve("not-pinned-yet.git").toString());
        builder.environment().put("PORELO_PINNED_REF", "refs/porelo/pinned/review");
        builder.environment().put("GIT_TERMINAL_PROMPT", "0");
        final Process process = builder.start();
        assertThat(process.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        final String said =
                new String(
                        process.getInputStream().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);

        assertThat(process.exitValue()).as(said).isZero();
        assertThat(said)
                .as("what the launch would report for a reviewer")
                .doesNotContain(TaskWorkspace.FETCH_FAILED)
                .doesNotContain(TaskWorkspace.EMPTY);
        assertThat(
                        git(workspace, "config", "--get-all", "remote.porelo.fetch")
                                .contains("refs/porelo/pinned/review"))
                .as("its pinned ref is still mapped for the fetch after the pin")
                .isTrue();
    }

    @Test
    void aTaskThatIsNoReviewerStillSaysItsRemoteCouldNotBeFetched(@TempDir Path root)
            throws Exception {

        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        final String script =
                TaskWorkspace.cloneScript(10)
                        .replace("cd " + TaskWorkspace.MOUNT + ";", "cd " + workspace + ";");
        final ProcessBuilder builder =
                new ProcessBuilder("sh", "-c", script).redirectErrorStream(true);
        builder.environment().put("PORELO_REMOTE_URL", root.resolve("missing.git").toString());
        builder.environment().put("GIT_TERMINAL_PROMPT", "0");
        final Process process = builder.start();
        assertThat(process.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        final String said =
                new String(
                        process.getInputStream().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);

        assertThat(said).contains(TaskWorkspace.FETCH_FAILED).contains(TaskWorkspace.EMPTY);
    }

    /**
     * Runs the script with a remote whose ssh refuses, as a forge refuses a task holding no key;
     * returns its output.
     */
    private String refusedFetch(final Path workspace) throws Exception {
        final String script =
                TaskWorkspace.cloneScript(10)
                        .replace("cd " + TaskWorkspace.MOUNT + ";", "cd " + workspace + ";");
        final ProcessBuilder builder =
                new ProcessBuilder("sh", "-c", script).redirectErrorStream(true);
        builder.environment().put("PORELO_REMOTE_URL", "git@forge.invalid:you/repo.git");
        builder.environment()
                .put(
                        "GIT_SSH_COMMAND",
                        "echo 'git@forge.invalid: Permission denied (publickey).' >&2; exit 255; :");
        builder.environment().put("GIT_TERMINAL_PROMPT", "0");
        final Process process = builder.start();
        assertThat(process.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue())
                .as("the script itself still ends well; the launch decides")
                .isZero();
        return new String(
                process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test
    void whatWasHandedInStaysNamedByItsPushPlaceAndAResumedTaskDoublesNothing(@TempDir Path root)
            throws IOException {

        final Path mirror = seededMirror(root, "main");
        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        runCloneScript(workspace, mirror, "refs/porelo/incoming/shell");
        assertThat(git(workspace, "status", "-sb").lines().findFirst().orElseThrow())
                .as("nothing done yet")
                .contains("porelo/main")
                .doesNotContain("ahead");
        git(workspace, "fetch", "porelo");

        Files.writeString(workspace.resolve("NEW.md"), "the agent's work\n");
        git(workspace, "add", "-A");
        git(workspace, "commit", "-q", "-m", "agent work");
        git(workspace, "push", "-q", "porelo");
        assertThat(git(workspace, "rev-list", "--count", "porelo/incoming/shell..HEAD").strip())
                .as("handed in")
                .isEqualTo("0");

        // Again, as a resumed task runs it: nothing doubles, nothing handed in is forgotten.
        runCloneScript(workspace, mirror, "refs/porelo/incoming/shell");
        assertThat(
                        git(workspace, "config", "--get-all", "remote.porelo.fetch")
                                .lines()
                                .filter(line -> line.contains("incoming"))
                                .count())
                .isEqualTo(1);
        assertThat(git(workspace, "rev-list", "--count", "porelo/incoming/shell..HEAD").strip())
                .isEqualTo("0");
        assertThat(git(workspace, "rev-parse", "--abbrev-ref", "@{upstream}").strip())
                .isEqualTo("porelo/main");
    }

    @Test
    void aPullTakesTheBranchTheTaskStartedFromWhileAPushGoesToItsOwnRef(@TempDir Path root)
            throws IOException {

        // The gate advertises its branches and never the incoming refs, so a branch tracking its
        // own ref made every 'git pull' fail: "the configured upstream ref was not fetched".
        final Path mirror = seededMirror(root, "develop");
        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        runCloneScript(workspace, mirror, "refs/porelo/incoming/shell");

        assertThat(git(workspace, "rev-parse", "--abbrev-ref", "@{upstream}").strip())
                .isEqualTo("porelo/develop");
        assertThat(git(workspace, "config", "remote.porelo.push").strip())
                .isEqualTo("HEAD:refs/porelo/incoming/shell");
        git(workspace, "pull", "-q");

        Files.writeString(workspace.resolve("NEW.md"), "the agent's work\n");
        git(workspace, "add", "-A");
        git(workspace, "commit", "-q", "-m", "agent work");
        git(workspace, "push", "-q");
        assertThat(git(mirror, "for-each-ref", "--format=%(refname)").lines())
                .contains("refs/porelo/incoming/shell")
                .doesNotContain("refs/heads/shell");
        assertThat(git(mirror, "rev-parse", "refs/heads/develop").strip())
                .as("the branch moves only when work is approved")
                .isNotEqualTo(git(workspace, "rev-parse", "HEAD").strip());

        // What the gate advertises, without the task's own ref: a pull still has its branch.
        git(mirror, "update-ref", "-d", "refs/porelo/incoming/shell");
        git(workspace, "pull", "-q");
    }

    @Test
    void sendsABarePushToTheGateRatherThanIntoTheMirror(@TempDir Path root) throws IOException {

        // Checking out from a remote-tracking branch makes the branch track porelo/main, so a bare
        // 'git push' landed on refs/heads/main in the mirror - reporting success while nothing ever
        // appeared for review. A push that silently misses the gate is the failure this product
        // exists to prevent, and it was one obvious command away.
        final Path mirror = seededMirror(root, "main");
        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        runCloneScript(workspace, mirror, "refs/porelo/incoming/shell");

        Files.writeString(workspace.resolve("NEW.md"), "the agent's work\n");
        git(workspace, "add", "-A");
        git(workspace, "commit", "-q", "-m", "agent work");
        git(workspace, "push");

        assertThat(git(mirror, "for-each-ref", "--format=%(refname)"))
                .contains("refs/porelo/incoming/shell");
        // And not onto the branch, which is where it used to go.
        assertThat(git(mirror, "rev-parse", "refs/heads/main"))
                .isNotEqualTo(git(workspace, "rev-parse", "HEAD"));
    }

    @Test
    void sendsABarePushFromABranchTheAgentMadeItself(@TempDir Path root) throws IOException {

        // An agent working on a branch of its own name, which is the ordinary case.
        final Path mirror = seededMirror(root, "main");
        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        runCloneScript(workspace, mirror, "refs/porelo/incoming/shell");

        git(workspace, "checkout", "-q", "-b", "what-the-agent-called-it");
        Files.writeString(workspace.resolve("NEW.md"), "the agent's work\n");
        git(workspace, "add", "-A");
        git(workspace, "commit", "-q", "-m", "agent work");
        git(workspace, "push");

        assertThat(git(mirror, "for-each-ref", "--format=%(refname)"))
                .contains("refs/porelo/incoming/shell");
    }

    @Test
    void keepsTheBarePushUnambiguousWhenTheAgentAddsARemote(@TempDir Path root) throws IOException {

        // What pushDefault is actually for, measured rather than assumed: with one remote git falls
        // back to it and the default is redundant, but an agent that adds the real upstream as a
        // second remote makes a bare push ambiguous - git 2.53 answers with a bare "git push
        // <Name>" usage line and sends nothing. The default keeps it going to the gate.
        final Path mirror = seededMirror(root, "main");
        final Path elsewhere = root.resolve("elsewhere.git");
        git(
                root,
                "clone",
                "-q",
                "--mirror",
                root.resolve("source").toString(),
                elsewhere.toString());
        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        runCloneScript(workspace, mirror, "refs/porelo/incoming/shell");
        git(workspace, "remote", "add", "upstream", elsewhere.toString());

        git(workspace, "checkout", "-q", "-b", "what-the-agent-called-it");
        Files.writeString(workspace.resolve("NEW.md"), "the agent's work\n");
        git(workspace, "add", "-A");
        git(workspace, "commit", "-q", "-m", "agent work");
        git(workspace, "push");

        assertThat(git(mirror, "for-each-ref", "--format=%(refname)"))
                .contains("refs/porelo/incoming/shell");
        assertThat(git(elsewhere, "for-each-ref", "--format=%(refname)"))
                .as("and not to the upstream the agent added")
                .doesNotContain("what-the-agent-called-it");
    }

    private void runCloneScript(Path workspace, Path mirror) {
        // The only substitution is the mount point: the container has /workspace and this machine
        // has a temporary directory. Everything else is the script that really runs.
        final String script =
                TaskWorkspace.cloneScript()
                        .replace("cd " + TaskWorkspace.MOUNT + ";", "cd " + workspace + ";");
        runner.runOrFail(
                new Command(
                        List.of("sh", "-c", script),
                        workspace,
                        Map.of("PORELO_REMOTE_URL", mirror.toString(), "GIT_TERMINAL_PROMPT", "0"),
                        null));
    }

    @Test
    void checksOutWhatItFetched(@TempDir Path root) throws IOException {

        // It used to fetch and stop, so every task began in a directory holding nothing but .git -
        // an agent asked to change a project could not see one file of it. Reported from a machine
        // where 'ls -alF' in the workspace showed exactly that.
        final Path mirror = seededMirror(root, "main");
        final Path workspace = Files.createDirectories(root.resolve("workspace"));

        runCloneScript(workspace, mirror);

        assertThat(workspace.resolve("README.md")).exists();
        assertThat(workspace.resolve("src/Main.java")).exists();
        assertThat(git(workspace, "rev-parse", "--abbrev-ref", "HEAD")).isEqualTo("main");
    }

    @Test
    void aCertifiedTasksGitSignsThroughItsGateAndAnUncertifiedOnesDoesNot(@TempDir Path root)
            throws IOException {
        final Path mirror = seededMirror(root, "main");
        final org.fuin.porelo.core.project.Project project =
                org.fuin.porelo.core.project.file.ProjectReader.read(
                        new java.io.StringReader(
                                """
                                project:
                                  name: "p"
                                  security_class: "guarded"
                                image:
                                  from: "ubuntu:24.04"
                                """),
                        "test");
        final TaskWorkspace workspace =
                TaskWorkspace.gated(
                        new org.fuin.porelo.gate.GitGate(
                                runner, mirror, org.fuin.porelo.gate.GateMode.GATEKEEPING, null),
                        "127.0.0.1");

        workspace.listensOn(41234);

        assertThat(workspace.environment(project, "t"))
                .containsEntry("GIT_CONFIG_COUNT", "1")
                .doesNotContainKey("PORELO_GATE_URL");

        workspace.certified("ssh-ed25519-cert-v01@openssh.com AAAAcert");
        assertThat(workspace.environment(project, "t"))
                .containsEntry("GIT_CONFIG_COUNT", "5")
                .containsValue("key::ssh-ed25519-cert-v01@openssh.com AAAAcert")
                .containsValue(SigningShim.MOUNT)
                .containsKey("PORELO_GATE_URL");
    }

    @Test
    void aTasksCommitIsAuthoredByTheNameItsAgentGoesBy(@TempDir Path root) throws IOException {

        // Every task's commits said 'agent', so a reviewer of a project with several repositories
        // could not tell from the log which agent wrote what.
        final Path mirror = seededMirror(root, "main");
        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        final org.fuin.porelo.core.project.Project project =
                org.fuin.porelo.core.project.file.ProjectReader.read(
                        new java.io.StringReader(
                                """
                                project:
                                  name: "p"
                                  security_class: "guarded"
                                image:
                                  from: "ubuntu:24.04"
                                repositories:
                                  backend:
                                    nickname: "Sea Lion"
                                """),
                        "test");
        final TaskWorkspace gated =
                TaskWorkspace.gated(
                        java.util.Objects.requireNonNull(project.repository("backend")),
                        new org.fuin.porelo.gate.GitGate(
                                runner, mirror, org.fuin.porelo.gate.GateMode.GATEKEEPING, null),
                        "127.0.0.1");
        gated.listensOn(41234);
        final Map<String, String> environment = gated.environment(project, "t");
        final Map<String, String> container = new java.util.HashMap<>();
        container.put("PORELO_GIT_NAME", environment.get("PORELO_GIT_NAME"));
        container.put("PORELO_REMOTE_URL", mirror.toString());
        container.put("GIT_TERMINAL_PROMPT", "0");
        container.put("GIT_CONFIG_GLOBAL", "/dev/null");
        final String script =
                TaskWorkspace.cloneScript()
                        .replace("cd " + TaskWorkspace.MOUNT + ";", "cd " + workspace + ";");
        runner.runOrFail(new Command(List.of("sh", "-c", script), workspace, container, null));

        Files.writeString(workspace.resolve("work.txt"), "done\n");
        runner.runOrFail(
                new Command(List.of("git", "add", "work.txt"), workspace, container, null));
        runner.runOrFail(
                new Command(
                        List.of("git", "commit", "-q", "-m", "work"), workspace, container, null));

        assertThat(git(workspace, "log", "-1", "--format=%an <%ae>"))
                .as("the whole nickname, spaces and all, at the task's address")
                .isEqualTo("Agent Sea Lion <agent@localhost>");
    }

    @Test
    void takesTheBranchTheMirrorActuallyHas(@TempDir Path root) throws IOException {

        // A repository seeded from a checkout on 'master' has no 'main' at all, and assuming one
        // would leave the workspace empty for exactly the projects that are oldest.
        final Path mirror = seededMirror(root, "master");
        final Path workspace = Files.createDirectories(root.resolve("workspace"));

        runCloneScript(workspace, mirror);

        assertThat(workspace.resolve("README.md")).exists();
        assertThat(git(workspace, "rev-parse", "--abbrev-ref", "HEAD")).isEqualTo("master");
    }

    @Test
    void findsTheBranchWhenTheMirrorCannotSayWhichItsHeadIs(@TempDir Path root) throws IOException {

        // A mirror made by 'git init --bare' has HEAD on refs/heads/main whatever is pushed into
        // it, so a repository on 'master' leaves HEAD naming a branch that does not exist. Then
        // 'git remote set-head -a' fails outright - "cannot determine remote HEAD" - and nothing
        // resolves refs/remotes/porelo/HEAD. Measured; this is the case the candidate list is for,
        // and it is how an empty gate mirror is created rather than a contrived one.
        final Path source = Files.createDirectories(root.resolve("source"));
        git(source, "init", "-q", "-b", "master", ".");
        Files.writeString(source.resolve("README.md"), "the project\n");
        git(source, "add", "-A");
        git(source, "commit", "-q", "-m", "initial");

        final Path mirror = root.resolve("mirror.git");
        git(root, "init", "-q", "--bare", mirror.toString());
        git(source, "push", "-q", mirror.toString(), "master");
        assertThat(Files.readString(mirror.resolve("HEAD"))).contains("refs/heads/main");

        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        runCloneScript(workspace, mirror);

        assertThat(workspace.resolve("README.md")).exists();
        assertThat(git(workspace, "rev-parse", "--abbrev-ref", "HEAD")).isEqualTo("master");
    }

    @Test
    void leavesAnEmptyMirrorAsAnEmptyWorkspace(@TempDir Path root) throws IOException {

        // A project with no history yet. It must succeed and check out nothing, rather than fail
        // and take the task down with it.
        final Path mirror = root.resolve("empty.git");
        git(root, "init", "-q", "--bare", mirror.toString());
        final Path workspace = Files.createDirectories(root.resolve("workspace"));

        runCloneScript(workspace, mirror);

        assertThat(workspace.resolve(".git")).isDirectory();
        try (var entries = Files.list(workspace)) {
            assertThat(entries.map(path -> path.getFileName().toString())).containsExactly(".git");
        }
    }

    @Test
    void neverThrowsAwayWorkWhenTheTaskIsResumed(@TempDir Path root) throws IOException {

        // The same script runs again on resume. A workspace holding commits the agent made, or
        // edits it has not committed, must survive that - which is why the checkout is guarded on
        // an unborn HEAD rather than on an empty directory.
        final Path mirror = seededMirror(root, "main");
        final Path workspace = Files.createDirectories(root.resolve("workspace"));
        runCloneScript(workspace, mirror);

        Files.writeString(workspace.resolve("NEW.md"), "the agent's own work\n");
        git(workspace, "add", "-A");
        git(workspace, "commit", "-q", "-m", "agent work");
        Files.writeString(workspace.resolve("README.md"), "edited, not committed\n");

        runCloneScript(workspace, mirror);

        assertThat(workspace.resolve("NEW.md")).exists();
        assertThat(Files.readString(workspace.resolve("README.md")))
                .isEqualTo("edited, not committed\n");
        assertThat(git(workspace, "log", "--oneline", "-1")).contains("agent work");
    }

    @Test
    void theGateAddressIsAConstantNotALookup() {

        // The name podman uses does not exist on the host, so resolving it here returned null and
        // the firewall rule for the gate was silently left out. It must be a constant.
        assertThat(TaskWorkspace.gateAddress()).isEqualTo("169.254.1.2");
    }

    @Test
    void readsTheHostFromAnSshRemote() {

        // Not a URL, and the common shape for a git remote. The firewall and the resolver both need
        // the host, so getting this wrong means an online task cannot reach its upstream.
        assertThat(TaskRunCommand.upstreamHost("git@forge.example:you/repo.git"))
                .isEqualTo("forge.example");
    }

    @Test
    void readsTheHostFromAnHttpsRemote() {

        assertThat(TaskRunCommand.upstreamHost("https://forge.example/you/repo.git"))
                .isEqualTo("forge.example");
        assertThat(TaskRunCommand.upstreamHost("https://user@git.example.com:8443/repo.git"))
                .isEqualTo("git.example.com");
    }

    @Test
    void saysNothingRatherThanGuessing() {

        // A host it cannot read must not become a firewall rule for the wrong name.
        assertThat(TaskRunCommand.upstreamHost(null)).isNull();
        assertThat(TaskRunCommand.upstreamHost("   ")).isNull();
        assertThat(TaskRunCommand.upstreamHost("/srv/git/repo.git")).isNull();
    }

    @Test
    void acceptsTheMappingPodmanWrites() {

        // Given
        final String hosts =
                """
                127.0.0.1\tlocalhost
                169.254.1.2\thost.containers.internal host.docker.internal
                """;

        // When & Then
        assertThat(TaskWorkspace.verify(hosts, "git gate")).isNull();
    }

    @Test
    void reportsADifferentAddress() {

        // Given
        final String hosts = "10.0.2.2\thost.containers.internal\n";

        // When
        final String result = TaskWorkspace.verify(hosts, "git gate");

        // Then
        assertThat(result).contains("10.0.2.2").contains("firewalled off");
    }

    @Test
    void reportsAMissingEntry() {

        // Given
        final String hosts = "127.0.0.1\tlocalhost\n";

        // When
        final String result = TaskWorkspace.verify(hosts, "git gate");

        // Then
        assertThat(result).contains("no host.containers.internal entry");
    }

    @Test
    void ignoresCommentsAndBlankLines() {

        // Given
        final String hosts =
                """
                # added by podman

                169.254.1.2\thost.containers.internal
                """;

        // When & Then
        assertThat(TaskWorkspace.verify(hosts, "git gate")).isNull();
    }
}
