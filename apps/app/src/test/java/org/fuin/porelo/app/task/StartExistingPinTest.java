package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.HostKinds;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins the complete lines, answers and exit codes a start brought back to an existing task, or
 * asked whether its credentials are ready, gives before anything is launched.
 *
 * <p>Pinned elsewhere in full, so not repeated here: the start's early refusals in {@link
 * StartRefusalPinTest}. Pinned by a part of its text only, in {@code TaskRunCommandTest}: the
 * running and ended-run refusals, the end that cannot be read yet, the repository and kind
 * refusals; this class pins their whole lines.
 *
 * <p>Not pinnable here: the refusal of a run whose last record could not be kept (it needs a
 * directory that cannot be written while the start can still read it), the points that need a real
 * podman, a real vault with its passphrase, an interactive answer, or the network.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class StartExistingPinTest {

    private static final String CONTAINER = "porelo-p-work";

    private static final String STOPPED =
            CONTAINER + "\tExited (0)\t\t\tp\tguarded\tp\t\tc0ffeec0ffee\n";

    private static final String RUNNING = STOPPED.replace("Exited (0)", "Up 4 minutes");

    private static final String PROJECT =
            """
            project: {name: p, security_class: guarded}
            image: {from: 'ubuntu:24.04'}
            """;

    private static final String HOST_KEY =
            "forge.example ssh-ed25519"
                    + " AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl";

    private static final String FINGERPRINT = "SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU";

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private final FakeCommandRunner runner =
            new FakeCommandRunner().answering("podman version", "5.8.1");

    @Test
    void aBranchGivenToATaskThatComesBackIsRefused(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);

        final LaunchExisting existing = start(context, request(dir).branch("feature/x"), false);

        assertRefused(
                existing,
                64,
                "porelo: "
                        + CONTAINER
                        + " was started with its branch, which stays as it was; start a new task"
                        + " for another branch\n");
    }

    @Test
    void aStartingBranchGivenToATaskThatComesBackIsRefused(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);

        final LaunchExisting existing =
                start(context, request(dir).base(new TaskBase("main", "FROM")), false);

        assertRefused(
                existing,
                64,
                "porelo: "
                        + CONTAINER
                        + " was started with its branch, which stays as it was; start a new task"
                        + " for another branch\n");
    }

    @Test
    void otherSubagentsThanTheTaskWasStartedWithAreRefused(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);

        final LaunchExisting existing = start(context, request(dir).subagents(2), false);

        assertRefused(
                existing,
                64,
                "porelo: "
                        + CONTAINER
                        + " was started with --subagents 0, which stays as it was; start it again"
                        + " without --subagents, or remove it and start a new task\n");
    }

    @Test
    void valuesGivenToATaskThatComesBackAreRefused(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);

        final LaunchExisting existing =
                start(
                        context,
                        request(dir)
                                .parameters(
                                        Map.of("kind", new Parameters.Given("feature", "--set"))),
                        false);

        assertRefused(
                existing,
                64,
                "porelo: "
                        + CONTAINER
                        + " was started with its values, which stay as they were; start it again"
                        + " without --set, --set-file and --set-env, or remove it and start a new"
                        + " task\n");
    }

    @Test
    void filesGivenToATaskThatComesBackAreRefused(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);

        final LaunchExisting existing =
                start(context, request(dir).given(Map.of("notes.txt", "/tmp/none")), false);

        assertRefused(
                existing,
                64,
                "porelo: "
                        + CONTAINER
                        + " was started with the files it was given, which stay as they were;"
                        + " start it again without --given, or remove it and start a new task\n");
    }

    @Test
    void aResultBoxGivenToATaskStartedWithoutOneIsRefused(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);

        final LaunchExisting existing = start(context, request(dir).result("notes"), false);

        assertRefused(
                existing,
                64,
                "porelo: "
                        + CONTAINER
                        + " was started without --result, which stays as it was; start it again"
                        + " without --result, or remove it and start a new task\n");
    }

    @Test
    void sessionEndChoicesTheTaskWasNotStartedWithAreRefused(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);

        final LaunchExisting existing = start(context, request(dir).stopOnExit(true), false);

        assertRefused(
                existing,
                64,
                "porelo: "
                        + CONTAINER
                        + " keeps the session end choices it was started with; start it again"
                        + " without --stop-on-exit and --end-with-agent, or give a new task name\n");
    }

    @Test
    void aModelOtherThanTheRecordedOneIsRefused(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        profile(context, "{\"version\":5,\"agent\":\"example\",\"mode\":\"shell\"}");

        final LaunchExisting existing = start(context, request(dir).model("other"), false);

        assertRefused(
                existing,
                64,
                "porelo: "
                        + CONTAINER
                        + " was started with the agent's default model; start it again without"
                        + " --model, or give a new task name to use another model\n");
    }

    @Test
    void anEffortOtherThanTheRecordedOneIsRefused(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        profile(context, "{\"version\":5,\"agent\":\"example\",\"mode\":\"shell\"}");

        final LaunchExisting existing = start(context, request(dir).effort("high"), false);

        assertRefused(
                existing,
                64,
                "porelo: "
                        + CONTAINER
                        + " was started with no effort; start it again without --effort, or give"
                        + " a new task name to use another effort\n");
    }

    @Test
    void aRepositoryOtherThanTheRecordedOneIsRefused(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED.replace("guarded\tp\t", "guarded\ta\t"));
        Files.writeString(
                dir.resolve("project.yml"),
                """
                project: {name: p, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                repositories:
                  a:
                    upstream: "https://example.org/a.git"
                  b:
                    upstream: "https://example.org/b.git"
                """);

        final LaunchExisting existing = start(context, request(dir).repository("b"), false);

        assertRefused(
                existing,
                64,
                "porelo: "
                        + CONTAINER
                        + " works on 'a', not 'b'. A task's repository is fixed when the task is"
                        + " created.\n");
    }

    @Test
    void aRepositoryTheProjectDoesNotNameIsRefused(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);

        final LaunchExisting existing = start(context, request(dir).repository("nowhere"), false);

        assertRefused(
                existing, 64, "porelo: Project 'p' has no repository 'nowhere'. It works in: p\n");
    }

    @Test
    void aRunningTaskIsAnsweredRunningAndSaysHowToGoIn(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        task(context, RUNNING);

        final LaunchExisting existing = start(context, request(dir), false);

        assertThat(existing.code()).isEqualTo(65);
        assertThat(existing.action()).isEqualTo("RUNNING");
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: "
                                + CONTAINER
                                + " is already running\n"
                                + "       go into it with 'porelo task attach "
                                + CONTAINER
                                + "'.\n");
        assertThat(out.toString()).isEqualTo("");
    }

    @Test
    void aRunningTaskAPersonGoesIntoIsAnsweredRunningWithoutAWord(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        task(context, RUNNING);

        final LaunchExisting existing = start(context, request(dir), true);

        assertThat(existing.code()).isZero();
        assertThat(existing.action()).isEqualTo("RUNNING");
        assertThat(err.toString()).isEqualTo("");
        assertThat(out.toString()).isEqualTo("");
    }

    // Harm: a task that comes back on a host is made to follow central first and is refused while
    // the host's copy is behind, so work already underway cannot be picked up again; only a new
    // task starts on central's newest main.
    @Test
    void aTaskThatComesBackOnAHostIsNotMadeToFollowCentral(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        task(context, RUNNING);
        // A host that carries the project: a new task of it would first ask the host to follow,
        // which this machine cannot do, so it would be refused.
        HostKinds.record(context.paths().hostDirectory(), "host");
        final Path carried =
                Files.createDirectories(
                        context.paths().hostDirectory().resolve("organization/projects"));
        Files.writeString(
                carried.resolve("p.json"),
                "{\"project\":\"p\",\"revision\":\"c0\","
                        + "\"address\":\"https://forge.example/p.git\",\"signing_keys\":[]}");

        final LaunchExisting existing = start(context, request(dir), true);

        assertThat(existing.code()).as("said: %s", err).isZero();
        assertThat(existing.action()).isEqualTo("RUNNING");
        assertThat(err.toString()).isEqualTo("");
    }

    // Harm: what the caller types for a task that comes back decides whether it follows central,
    // so the same task is refused for its host's copy with values and let through without.
    @Test
    void aTaskThatComesBackOnAHostIsJudgedTheSameWithAndWithoutValues(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        task(context, STOPPED);
        HostKinds.record(context.paths().hostDirectory(), "host");
        final Path carried =
                Files.createDirectories(
                        context.paths().hostDirectory().resolve("organization/projects"));
        Files.writeString(
                carried.resolve("p.json"),
                "{\"project\":\"p\",\"revision\":\"c0\","
                        + "\"address\":\"https://forge.example/p.git\",\"signing_keys\":[]}");

        final LaunchExisting with =
                start(
                        context,
                        request(dir)
                                .parameters(
                                        Map.of("kind", new Parameters.Given("feature", "--set"))),
                        false);

        assertThat(with.reason())
                .as("refused for its values, not for central: %s", err)
                .isNotEqualTo(StartRefusal.CENTRAL_BEHIND);
        assertThat(err.toString()).doesNotContain("central");
    }

    @Test
    void aRunningTaskWithoutRegisteredHooksIsRefused(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, RUNNING);

        final LaunchExisting existing = start(context, request(dir), false);

        assertRefused(
                existing,
                69,
                "porelo: the hook descriptors name binaries that are not installed, run 'porelo setup'"
                        + " again\n",
                "hooks     registered with podman, 6 files\n");
    }

    @Test
    void aStoppedTaskWithoutRegisteredHooksIsRefused(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);

        final LaunchExisting existing = start(context, request(dir), false);

        assertRefused(
                existing,
                69,
                "porelo: the hook descriptors name binaries that are not installed, run 'porelo setup'"
                        + " again\n",
                "hooks     registered with podman, 6 files\n");
    }

    @Test
    void aSavedTaskWhoseTokensAreNotKeptCannotComeBack(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        savedGate(context);

        final LaunchExisting existing = start(context, request(dir), false);

        assertThat(existing.code()).isEqualTo(69);
        assertThat(existing.action()).isEqualTo("PREDATES_RESTART");
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: the machine restarted since "
                                + CONTAINER
                                + " last ran, and its tokens were not\n"
                                + "       kept - the vault was locked or absent when it started -"
                                + " so it cannot come back\n"
                                + "       whole. The workspace is still inside it:\n"
                                + "\n"
                                + "         podman cp "
                                + CONTAINER
                                + ":/workspace ./recovered\n"
                                + "\n"
                                + "       Then discard it with 'porelo task remove "
                                + CONTAINER
                                + " --force'.\n");
        assertThat(out.toString()).isEqualTo("");
    }

    @Test
    void aRecordedProviderCredentialThatIsMissingRefusesTheStart(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        profile(
                context,
                "{\"version\":5,\"agent\":\"example\",\"mode\":\"agent\",\"provider\":\"anthropic\"}");

        final LaunchExisting existing = start(context, request(dir).mode(TaskMode.AGENT), false);

        assertThat(existing.code()).isEqualTo(69);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: the vault holds no credential for 'anthropic'\n"
                                + "porelo: nothing was created; Store its key first with 'porelo"
                                + " vault put anthropic'; \n");
        assertThat(out.toString()).isEqualTo("");
    }

    @Test
    void aTaskNameAnotherStartHoldsIsRefused(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        try (var claim =
                new org.fuin.porelo.app.taskstate.TaskReservations(context)
                        .reserve("web", "x", "porelo-w_x", "first")) {}
        Files.writeString(
                dir.resolve("project.yml"),
                "project: {name: web-app, short: w, security_class: guarded}\n"
                        + "image: {from: 'ubuntu:24.04'}\n");

        final TaskLaunch launch =
                new TaskLaunch(context, request(dir).task("x").repository("web-app").build());
        final LaunchExisting existing =
                launch.startExisting(
                        new PrintedNotices(new PrintWriter(out, true), new PrintWriter(err, true)),
                        false);

        assertThat(existing.code()).isEqualTo(64);
        assertThat(existing.container()).isEqualTo("porelo-w_x");
        assertThat(existing.project()).isEqualTo("web-app");
        assertThat(launch.containerNameTaken().ownerProject).isEqualTo("web");
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: container porelo-w_x belongs to project web, task x; choose"
                                + " another task name\n");
        assertThat(out.toString()).isEqualTo("");
    }

    @Test
    void aDryRunNeedsNoCredentialsAndSaysNothing(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final TaskLaunch launch = new TaskLaunch(context, request(dir).dryRun(true).build());

        assertThat(
                        launch.credentialsReady(
                                        new PrintedNotices(
                                                new PrintWriter(out, true),
                                                new PrintWriter(err, true)))
                                .isEmpty())
                .isTrue();
        assertThat(launch.credentialCheckCode()).isEqualTo(69);
        assertThat(err.toString()).isEqualTo("");
        assertThat(out.toString()).isEqualTo("");
    }

    @Test
    void aDestinationNobodyDeclaredIsRefusedBeforeTheVaultIsAsked(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        Files.writeString(dir.resolve("project.yml"), PROJECT + "credentials: {forge: nowhere}\n");

        final TaskLaunch launch =
                new TaskLaunch(
                        context, request(dir).mode(TaskMode.UNATTENDED).prompt("work").build());

        assertThat(
                        launch.credentialsReady(
                                        new PrintedNotices(
                                                new PrintWriter(out, true),
                                                new PrintWriter(err, true)))
                                .isEmpty())
                .isFalse();
        assertThat(launch.credentialCheckCode()).isEqualTo(69);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: the project names credential 'forge' for 'nowhere', and no"
                                + " destination or provider of that name is declared here\n"
                                + "porelo: nothing was created; declare it in "
                                + context.paths().xdg().data().resolve("destinations")
                                + ", or correct what names it\n");
        assertThat(out.toString()).isEqualTo("");
    }

    @Test
    void aValueTheProjectRequiresIsRefusedWithNothingCreated(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        Files.writeString(dir.resolve("project.yml"), PROJECT);

        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        request(dir)
                                .parameters(
                                        Map.of("kind", new Parameters.Given("feature", "--set")))
                                .build());

        assertThat(
                        launch.credentialsReady(
                                        new PrintedNotices(
                                                new PrintWriter(out, true),
                                                new PrintWriter(err, true)))
                                .isEmpty())
                .isFalse();
        assertThat(launch.credentialCheckCode()).isEqualTo(64);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: no parameter 'kind' is declared; the project declares none\n"
                                + "porelo: nothing was created\n");
        assertThat(out.toString()).isEqualTo("");
    }

    @Test
    void anAgentNobodyInstalledIsRefusedInThePreflight(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);

        final TaskLaunch launch =
                new TaskLaunch(context, request(dir).agentName("nowhere").build());

        assertThat(
                        launch.credentialsReady(
                                        new PrintedNotices(
                                                new PrintWriter(out, true),
                                                new PrintWriter(err, true)))
                                .isEmpty())
                .isFalse();
        assertThat(launch.credentialCheckCode()).isEqualTo(69);
        assertThat(err.toString())
                .isEqualTo("porelo: No agent named 'nowhere' is installed. Found: none\n");
        assertThat(out.toString()).isEqualTo("");
    }

    @Test
    void aMissingModelCredentialIsRefusedInThePreflight(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        stub(context, dir);

        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        request(dir)
                                .agentName(org.fuin.porelo.app.FixtureAgent.name())
                                .providerName("anthropic")
                                .mode(TaskMode.AGENT)
                                .build());

        assertThat(
                        launch.credentialsReady(
                                        new PrintedNotices(
                                                new PrintWriter(out, true),
                                                new PrintWriter(err, true)))
                                .isEmpty())
                .as("said: %s", err)
                .isFalse();
        assertThat(launch.credentialCheckCode()).isEqualTo(69);
        assertThat(launch.credentialRefusal())
                .isEqualTo(
                        new TaskLaunch.CredentialRefusal(
                                org.fuin.porelo.app.FixtureAgent.name(), false, null));
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: the vault holds no credential for 'anthropic'\n"
                                + "porelo: nothing was created; the agent would start without a"
                                + " credential and fail on its first request. Store its key first"
                                + " with 'porelo vault put anthropic'; '--attach shell' starts the"
                                + " task without one.\n");
        assertThat(out.toString())
                .isEqualTo(
                        "agent "
                                + org.fuin.porelo.app.FixtureAgent.name()
                                + ", named with --agent\n");
    }

    @Test
    void aRunWhoseEndCannotBeReadYetIsRefusedWithTenSecondsToWait(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        profile(context, "{\"version\":5,\"agent\":\"example\",\"mode\":\"shell\"}");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState(CONTAINER));
        Files.writeString(state.resolve("task.log"), "ended\n");
        new TaskRunRecords(context)
                .started(CONTAINER, "p", null, java.util.Map.of(), "preview", null, "default");
        org.fuin.porelo.app.model.RunLimit.started(
                state,
                30,
                java.time.Instant.now().minusSeconds(60),
                new org.fuin.porelo.app.model.RunLimit.Waiter(Integer.MAX_VALUE, 1L),
                new org.fuin.porelo.app.model.RunLimit.Run("aaaa", MachineBoot.current(), true));

        final LaunchExisting existing = start(context, request(dir), false);

        assertThat(existing.code()).isEqualTo(75);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: the last run of "
                                + CONTAINER
                                + " ended just now and how cannot be read yet; start it again in"
                                + " about ten seconds\n");
        assertThat(out.toString()).isEqualTo("");
    }

    @Test
    void aStoppedTaskIsBroughtBackAndAnsweredResume(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        task(context, STOPPED);
        runner.answering("{{.State.Pid}}", ProcessHandle.current().pid() + " a1b2c3d4e5f6");
        runner.answering("container inspect", "c0ffeec0ffee");
        LegacyTaskFixture.resolverAndProxy(context, CONTAINER);

        final LaunchExisting existing = start(context, request(dir), false);

        assertThat(existing.code()).as("said: %s", err).isZero();
        assertThat(existing.action()).isEqualTo("RESUME");
        assertThat(existing.reason()).isNull();
        assertThat(err.toString()).isEqualTo("");
        assertThat(out.toString().replace(dir.toString(), "<dir>"))
                .isEqualTo(
                        "started   "
                                + CONTAINER
                                + "\nhelpers   1 of 1 started\n"
                                + "workspace kept, with everything the agent had done in it\n"
                                + "logs      "
                                + "<dir>/run/porelo/"
                                + CONTAINER
                                + "\nattach    porelo task attach "
                                + CONTAINER
                                + "\n");
    }

    @Test
    void aSavedTaskWhoseTokensWaitInAShutVaultIsAnsweredNeedsVault(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        savedGate(context);
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), "test passphrase".toCharArray());

        final LaunchExisting existing = start(context, request(dir), false);

        assertThat(existing.code()).as("said: %s", err).isEqualTo(69);
        assertThat(existing.action()).isEqualTo("NEEDS_VAULT");
        assertThat(existing.reason()).isEqualTo(StartRefusal.VAULT_LOCKED);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: the machine restarted since "
                                + CONTAINER
                                + " last ran, and bringing it back\n"
                                + "       needs its two tokens from the vault, which is locked.\n"
                                + "       Unlock it with 'porelo vault unlock', then start the task"
                                + " again.\n");
        assertThat(out.toString()).isEqualTo("");
    }

    @Test
    void aStoppedTaskAHeldStartWouldRunUnattendedIsRefusedForTheHold(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        final Path file = context.paths().tasks().startsLetGo();
        Files.createDirectories(file.getParent());
        Files.writeString(
                file, "{\"boot\": \"00000000-0000-0000-0000-000000000000\", \"initStart\": 1}");

        final LaunchExisting existing = start(context, request(dir).prompt("go on"), false);

        assertThat(existing.reason()).as("said: %s", err).isEqualTo(StartRefusal.STARTS_HELD);
        assertThat(existing.action()).isNull();
        assertThat(err.toString())
                .startsWith(
                        "porelo: unattended starts of this account are held after a restart of the"
                                + " host (")
                .endsWith("); nothing was made, and 'porelo lift restart' lets them go on\n");
        assertThat(out.toString()).isEqualTo("");
    }

    @Test
    void aStoppedUnattendedTaskWhoseCertificateEndedIsRefusedWithTheEndTime(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        task(context, STOPPED);
        profile(
                context,
                "{\"version\": 1, \"mode\": \""
                        + TaskMode.UNATTENDED.wire()
                        + "\", \"startedAt\": \"2026-01-01T00:00:00Z\"}");
        org.fuin.porelo.app.model.TaskState.certifiedUntil(
                context.paths().tasks().taskRecord(CONTAINER),
                java.time.Instant.parse("2026-01-01T00:00:00Z"));

        final LaunchExisting existing = start(context, request(dir), false);

        assertThat(existing.reason())
                .as("said: %s", err)
                .isEqualTo(StartRefusal.CERTIFICATION_REFUSED);
        assertThat(existing.action()).isNull();
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: its certificate ended at 2026-01-01T00:00:00Z; certify it anew with"
                                + " 'porelo task certify "
                                + CONTAINER
                                + "' and start it again\n");
        assertThat(out.toString()).isEqualTo("");
    }

    @Test
    void aTaskWithNoRecordOfItsPartsIsRefusedAsChangedRights(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        LegacyTaskFixture.record(context, CONTAINER, "p", "c0ffeec0ffee");
        runner.answering("ps", STOPPED);

        final LaunchExisting existing = start(context, request(dir), false);

        assertThat(existing.reason()).as("said: %s", err).isEqualTo(StartRefusal.RIGHTS_CHANGED);
        assertThat(existing.action()).isNull();
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: "
                                + CONTAINER
                                + ": it has no record of what it may do, as a task made by an older"
                                + " Porelo has none; remove it and start a new task\n");
        assertThat(out.toString()).isEqualTo("");
    }

    @Test
    void partsThatBreakARuleAreRefusedAsBroken(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        RunPlace.recordParts(
                context.paths().tasks().taskRecord(CONTAINER),
                TaskParts.anothersWork(List.of(org.fuin.porelo.gate.review.Right.PUSH)));

        final LaunchExisting existing = start(context, request(dir), false);

        assertThat(existing.reason()).as("said: %s", err).isEqualTo(StartRefusal.PARTS_BROKEN);
        assertThat(existing.action()).isNull();
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: " + CONTAINER + ": StartRuleBroken: foreignWorkLeadsOut (push)\n");
        assertThat(out.toString()).isEqualTo("");
    }

    @Test
    void aRecordedEffortItsAgentNoLongerTakesIsRefusedBeforeTheTaskComesBack(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        stub(context, dir);
        profile(
                context,
                "{\"version\":5,\"agent\":\""
                        + org.fuin.porelo.app.FixtureAgent.name()
                        + "\",\"mode\":\"shell\",\"effort\":\"high\"}");

        final LaunchExisting existing = start(context, request(dir), false);

        assertThat(existing.reason()).as("said: %s", err).isEqualTo(StartRefusal.EFFORT_GONE);
        assertThat(existing.action()).isNull();
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: "
                                + CONTAINER
                                + " was started with effort 'high', which "
                                + org.fuin.porelo.app.FixtureAgent.name()
                                + " no longer takes; it takes no effort now. A task keeps its effort:"
                                + " start a new task to use another\n");
        assertThat(out.toString()).isEqualTo("");
    }

    private void assertRefused(
            final LaunchExisting existing, final int code, final String expected) {
        assertRefused(existing, code, expected, "");
    }

    private void assertRefused(
            final LaunchExisting existing,
            final int code,
            final String expected,
            final String said) {
        assertThat(existing).as("said: %s", err).isNotNull();
        assertThat(existing.code()).as("said: %s", err).isEqualTo(code);
        assertThat(err.toString()).isEqualTo(expected);
        assertThat(out.toString()).isEqualTo(said);
    }

    @Test
    void aHostNeverMetIsNeverTrustedByYesAlone(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        runner.answering("ssh-keyscan", HOST_KEY + "\n");
        final List<String> asked = new java.util.ArrayList<>();

        assertThat(trusting(context, dir, asked, "", true)).isFalse();

        assertThat(err.toString())
                .isEqualTo(
                        "porelo: forge.example offers:\n"
                                + "    ssh-ed25519          "
                                + FINGERPRINT
                                + "\n"
                                + "porelo: this machine has never met forge.example; run 'porelo"
                                + " credentials trust-host forge.example'\n");
        assertThat(asked)
                .as("--yes does not answer a trust question")
                .containsExactly(
                        "this machine has never met forge.example. Trust its ssh-ed25519 key "
                                + FINGERPRINT
                                + ", as its owner publishes it? [y/N]");
    }

    @Test
    void aHostNeverMetIsTrustedWhenThePersonAnswersYes(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        runner.answering("ssh-keyscan", HOST_KEY + "\n");
        final List<String> asked = new java.util.ArrayList<>();

        assertThat(trusting(context, dir, asked, "y", false)).isTrue();

        assertThat(err.toString())
                .isEqualTo(
                        "porelo: forge.example offers:\n"
                                + "    ssh-ed25519          "
                                + FINGERPRINT
                                + "\n");
        assertThat(asked)
                .containsExactly(
                        "this machine has never met forge.example. Trust its ssh-ed25519 key "
                                + FINGERPRINT
                                + ", as its owner publishes it? [y/N]");
    }

    private boolean trusting(
            final PoreloContext context,
            final Path dir,
            final List<String> asked,
            final String answer,
            final boolean yes)
            throws IOException {
        final LaunchRequest launchRequest = request(dir).build();
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        launchRequest,
                        new org.fuin.porelo.app.model.StartSteps(step -> {}),
                        LaunchOptions.builder(launchRequest)
                                .offering(
                                        new org.fuin.porelo.app.account.Offer(
                                                question -> {
                                                    asked.add(question);
                                                    return answer;
                                                },
                                                false,
                                                yes,
                                                null))
                                .build());
        return launch.trustUnmet(
                        "forge.example",
                        new PrintedNotices(
                                new PrintWriter(java.io.Writer.nullWriter()),
                                new PrintWriter(err, true)))
                .known();
    }

    private LaunchExisting start(
            final PoreloContext context,
            final LaunchRequest.Builder request,
            final boolean goingIn) {
        // The host's record is the test's own file, read as root's.
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        request.build(),
                        new org.fuin.porelo.app.model.StartSteps(step -> {}),
                        HostKinds.reading(context, context.paths().hostProgram()),
                        null);
        final LaunchExisting existing =
                launch.startExisting(
                        new PrintedNotices(new PrintWriter(out, true), new PrintWriter(err, true)),
                        goingIn);
        assertThat(existing).as("said: %s %s", err, runner.lines()).isNotNull();
        return existing;
    }

    private static LaunchRequest.Builder request(final Path dir) throws IOException {
        final Path file = dir.resolve("project.yml");
        if (!Files.exists(file)) {
            Files.writeString(file, PROJECT);
        }
        return LaunchRequest.builder()
                .task("work")
                .projectFile(file)
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .tokenHours(8)
                .upstream(null)
                .noGate(false)
                .dryRun(false)
                .clearance("deny")
                .keep(true)
                .mode(TaskMode.SHELL)
                .minutes(1)
                .repository("p");
    }

    private void task(final PoreloContext context, final String row) throws IOException {
        task(context, row, "p");
    }

    private void task(final PoreloContext context, final String row, final String recordedProject)
            throws IOException {
        LegacyTaskFixture.record(context, CONTAINER, recordedProject, "c0ffeec0ffee");
        RunPlace.recordParts(context.paths().tasks().taskRecord(CONTAINER), TaskParts.ownWork());
        runner.answering("ps", row);
    }

    private static void profile(final PoreloContext context, final String json) throws IOException {
        Files.writeString(
                Files.createDirectories(context.paths().tasks().taskRecord(CONTAINER))
                        .resolve(TaskProfile.FILE),
                json);
    }

    private static void savedGate(final PoreloContext context) throws IOException {
        final Path saved = Files.createDirectories(context.paths().tasks().taskRecord(CONTAINER));
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        List.of("porelo", "gate", "serve"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(saved);
    }

    private PoreloContext context(final Path dir) throws IOException {
        final XdgPaths paths =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final XdgPaths xdg =
                new XdgPaths(
                        paths.config(),
                        paths.data(),
                        paths.state(),
                        org.fuin.porelo.app.testsupport.SocketPaths.shortest(paths.runtime()),
                        paths.home());
        final PoreloContext context =
                new PoreloContext(
                                runner,
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> {
                                    throw new AssertionError(
                                            "a start brought back must never attach");
                                })
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        final Path providers =
                Files.createDirectories(context.paths().xdg().data().resolve("providers"));
        Files.writeString(
                providers.resolve("anthropic.yaml"),
                """
                name: anthropic
                upstream: https://provider.example.org
                dialects: {anthropic-messages: ""}
                token_env: {_default: ANTHROPIC_API_KEY}
                """);
        return context;
    }

    private void stub(final PoreloContext context, final Path dir) throws Exception {
        final Path agents =
                Files.createDirectories(context.paths().xdg().data().resolve("adapters"));
        final String name = org.fuin.porelo.app.FixtureAgent.name();
        final Path definition = agents.resolve(name + ".yaml");
        Files.copy(org.fuin.porelo.app.FixtureAgent.definition(), definition);
        final Path executable = org.fuin.porelo.testing.Adapters.file(agents, name);
        Files.writeString(
                executable,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + TaskRunCommandTest.PreviewAgent.class.getName()
                        + "' '"
                        + definition
                        + "' \"$@\"\n");
        executable.toFile().setExecutable(true);
    }

    private static void installHooks(final PoreloContext context) throws IOException {
        final Path bin = Files.createDirectories(context.paths().binaryDirectory());
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = Files.writeString(bin.resolve(name), "#!/bin/sh\n");
            Files.setPosixFilePermissions(
                    binary, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
    }
}
