package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.app.AgentChoiceTest;
import org.fuin.porelo.app.HelperStandIn;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.PlacedFixture;
import org.fuin.porelo.app.PlantedLog;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.ProviderRecords;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.HostKinds;
import org.fuin.porelo.app.messaging.TransportLifecycle;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.app.testsupport.TestSshAgent;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.TaskParts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/** Scenarios sharing the same command fixture. */
@org.junit.jupiter.api.extension.ExtendWith({OwnPorelo.class, NoPodman.class})
class TaskRunCommandResumeTest extends TaskRunCommandSupport {

    @Test
    void aSessionAskedForAtOnceIsNotStartedWhileTheLastRunsFileCannotBeKept(@TempDir Path dir)
            throws IOException {
        final String container = "porelo-uc-shell";
        final PoreloContext context = attendedTask(dir, container, null);
        keepingFails(handedBack(context));
        detachedStartExit = 0;

        final StartResult.Failed refused =
                AttendedSessionStart.start(context, container, "uc", OPENING, new Said());

        assertThat(detachedStarts).as("no agent beside the one copy").isEmpty();
        assertThat(refused).isNotNull();
        assertThat(context.paths().tasks().containerState(container).resolve("opening"))
                .as("kept for the next attach")
                .hasContent(OPENING);
    }

    @Test
    void aTaskWhoseLimitEndedItsRunWhileItsAgentStillRunsIsAlreadyRunning(@TempDir Path dir)
            throws IOException {
        // The end at the limit is recorded before the stop, and a stop that failed left the agent
        // running: a second one was started beside it.
        final PoreloContext context = endedRunContext(dir, true);
        final Path state = context.paths().tasks().containerState("porelo-uc-shell");
        Files.writeString(state.resolve("task.log"), "working\n");
        RunLimit.started(state, 30, java.time.Instant.now().minusSeconds(1900), GONE_WAITER);
        RunLimit.ended(state, 30, java.time.Instant.now().minusSeconds(100));
        runner.answering(" top ", NO_AGENT_RUNS + "/usr/local/bin/preview -p do the work\n");

        assertRefusedAsRunning(context, dir, "working\n");
    }

    @Test
    void aTaskWhoseLogReadsAsEndedWhileItsRunIsStillWaitedOnIsAlreadyRunning(@TempDir Path dir)
            throws IOException {
        // A log that reads as ended and was quiet is not a run that ended while its waiter waits.
        final PoreloContext context = endedRunContext(dir, true);
        final Path state = context.paths().tasks().containerState("porelo-uc-shell");
        final ProcessHandle parent =
                ProcessHandle.current()
                        .parent()
                        .orElseThrow(() -> new IllegalStateException("a parent"));
        RunLimit.started(
                state,
                30,
                java.time.Instant.now().minusSeconds(60),
                new RunLimit.Waiter(
                        parent.pid(),
                        org.fuin.porelo.wire.ProcessStart.ticks(parent.pid()).orElse(null)));

        assertRefusedAsRunning(context, dir, "ended\n");
    }

    @Test
    void aTaskWhoseAgentAPersonRunsInItsSessionIsAlreadyRunning(@TempDir Path dir)
            throws IOException {
        // An agent run in the task's session writes no log, and an earlier run's log read as ended.
        final PoreloContext context = endedRunContext(dir, true);
        runner.answering(" top ", NO_AGENT_RUNS + "/usr/bin/node /usr/local/bin/preview\n");

        assertRefusedAsRunning(context, dir, "ended\n");
    }

    @Test
    void aTaskWhoseAgentRunsBehindAnInterpretersOptionsIsAlreadyRunning(@TempDir Path dir)
            throws IOException {
        // Its path was the fourth word, and only the first three were read.
        final PoreloContext context = endedRunContext(dir, true);
        runner.answering(
                " top ",
                NO_AGENT_RUNS
                        + "/usr/bin/node --enable-source-maps --no-warnings /opt/preview.mjs\n");

        assertRefusedAsRunning(context, dir, "ended\n");
    }

    @Test
    void aTmuxThatNamesTheAgentItStartedIsNotTheAgentRunning(@TempDir Path dir) throws IOException {
        // The session's tmux names the agent on its command line, which is no agent running.
        final PoreloContext context = endedRunContext(dir, true);
        runner.answering(
                " top ", NO_AGENT_RUNS + "tmux new-session -d -s porelo /usr/local/bin/preview\n");
        assertThat(RunEndedReading.works(context, "porelo-uc-shell"))
                .as("a window may offer the next run")
                .isFalse();
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);

        final int code =
                withEchoingPodman(
                        dir,
                        () ->
                                startAt(
                                        context,
                                        false,
                                        "-p",
                                        project,
                                        "--detach",
                                        "--prompt",
                                        "read the refusal"));

        assertThat(code).as("said: %s", err).isZero();
        assertThat(err.toString()).doesNotContain("already running");
        assertThat(taskLog(context)).contains("preview read the refusal");
    }

    @Test
    void aTaskWhoseProcessesCannotBeReadIsAlreadyRunning(@TempDir Path dir) throws IOException {
        // What cannot be read is no proof that nothing runs.
        final PoreloContext context = endedRunContext(dir, true);
        runner.failing(" top ", 125, "Error: no such container\n");

        assertRefusedAsRunning(context, dir, "ended\n");
    }

    @Test
    void aTaskWhoseRunLimitRecordCannotBeReadIsAlreadyRunning(@TempDir Path dir)
            throws IOException {
        // A record that cannot be read may name a waiter that still waits.
        final PoreloContext context = endedRunContext(dir, true);
        Files.writeString(
                context.paths().tasks().containerState("porelo-uc-shell").resolve(RunLimit.GIVEN),
                "{\"minutes\": 30, \"waiterPid\":");

        assertRefusedAsRunning(context, dir, "ended\n");
    }

    @Test
    void aRunThatEndsIsClosedWithItsEnd(@TempDir Path dir) throws IOException {
        final PoreloContext context = endedRunContext(dir, true);
        final Path state = context.paths().tasks().containerState("porelo-uc-shell");
        new TaskRunRecords(context)
                .started(
                        "porelo-uc-shell",
                        "uc",
                        null,
                        java.util.Map.of(),
                        "preview",
                        null,
                        "default");
        runner.answering("systemctl is-system-running", "running\n");

        assertThat(runAgain(context, dir)).as("said: %s", err).isZero();

        assertThat(workRecord(context)).containsEntry("end", "done");
        assertThat(RunLimit.open(state)).as("closed").isNull();
        assertThat(RunLimit.mayBeWaitedOn(state, waiter -> true)).isFalse();
    }

    @Test
    void aRunThatEndsAsTheMachineGoesDownIsLeftOpen(@TempDir Path dir) throws IOException {
        // A shutdown ends the client and the agent while the waiter still waits: it recorded the
        // run as failed, though nothing but the restart interrupted it.
        final PoreloContext context = endedRunContext(dir, true);
        final Path state = context.paths().tasks().containerState("porelo-uc-shell");
        new TaskRunRecords(context)
                .started(
                        "porelo-uc-shell",
                        "uc",
                        null,
                        java.util.Map.of(),
                        "preview",
                        null,
                        "default");
        Files.createDirectories(
                new TaskRepositories(context.paths(), "porelo-uc-shell").directory(true));
        runner.answering("systemctl is-system-running", "stopping\n");

        assertThat(runAgain(context, dir)).as("said: %s", err).isZero();
        assertThat(taskLog(context)).as("it ran").contains("go on");

        assertThat(workRecord(context).get("endedAt")).as("said: %s", err).isNull();
        final RunLimit.Open open = RunLimit.open(state);
        assertThat(open).isNotNull();
        assertThat(open.waited(state, waiter -> true)).as("let go").isFalse();
        assertThat(runner.invocations().stream().map(command -> command.describe()))
                .as("its task is neither stopped nor removed")
                .noneMatch(
                        line -> line.startsWith("podman rm ") || line.startsWith("podman stop "));
    }

    @Test
    void aRunWhoseWaitIsInterruptedIsLeftOpenWithItsTask(@TempDir Path dir) throws Exception {
        // The agent goes on: its task was stopped under it, and a half-written result kept.
        final PoreloContext context = endedRunContext(dir, true);
        final Path state = context.paths().tasks().containerState("porelo-uc-shell");
        new TaskRunRecords(context)
                .started(
                        "porelo-uc-shell",
                        "uc",
                        null,
                        java.util.Map.of(),
                        "preview",
                        null,
                        "default");
        Files.createDirectories(
                new TaskRepositories(context.paths(), "porelo-uc-shell").directory(true));
        runner.answering("systemctl is-system-running", "running\n");
        final Thread waiting = Thread.currentThread();
        final java.util.concurrent.atomic.AtomicBoolean gaveUp =
                new java.util.concurrent.atomic.AtomicBoolean();
        // The helper interrupts only while the run is inside startAt, under this lock, so an
        // interrupt can never reach the test's own join after it.
        final Object inRun = new Object();
        final boolean[] running = {true};
        final java.util.concurrent.atomic.AtomicBoolean delivered =
                new java.util.concurrent.atomic.AtomicBoolean();
        final Thread interrupting =
                Thread.ofPlatform()
                        .daemon()
                        .start(
                                () -> {
                                    final long deadline =
                                            System.nanoTime()
                                                    + java.time.Duration.ofSeconds(30).toNanos();
                                    while (RunLimit.open(state) == null
                                            || RunLimit.open(state).client() == null) {
                                        if (System.nanoTime() > deadline) {
                                            // Released rather than waited on for ever: the test
                                            // fails below, with the reason.
                                            gaveUp.set(true);
                                            break;
                                        }
                                        Thread.onSpinWait();
                                    }
                                    synchronized (inRun) {
                                        if (running[0]) {
                                            delivered.set(true);
                                            waiting.interrupt();
                                        }
                                    }
                                });

        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);
        final int code =
                withPodman(
                        dir,
                        "sleep 5",
                        () ->
                                startAt(
                                        context,
                                        false,
                                        "-p",
                                        project,
                                        "--detach",
                                        "--prompt",
                                        "go on"));
        synchronized (inRun) {
            running[0] = false;
        }
        boolean joined = false;
        while (!joined) {
            try {
                interrupting.join();
                joined = true;
            } catch (InterruptedException ex) {
                // Not ours to end the test with: the assertions below say what went wrong.
            }
        }
        Thread.interrupted();

        assertThat(delivered.get())
                .as("the interrupt reached the run while it was open, not after it; said: %s", err)
                .isTrue();
        assertThat(gaveUp.get())
                .as("the run opened its client within 30 seconds; said: %s", err)
                .isFalse();
        assertThat(code).as("said: %s", err).isNotZero();
        assertThat(err.toString())
                .as("its task's end is not even begun")
                .doesNotContain("cleaning up after it");
        assertThat(workRecord(context).get("endedAt")).as("said: %s", err).isNull();
        assertThat(RunLimit.open(state)).isNotNull();
        assertThat(runner.invocations().stream().map(command -> command.describe()))
                .as("its task is neither stopped nor removed")
                .noneMatch(
                        line -> line.startsWith("podman rm ") || line.startsWith("podman stop "));
    }

    @Test
    void aRunWhoseClientIsGoneIsSettledOnceItsAgentRunsNoMore(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = endedRunContext(dir, true);
        final String container = "porelo-uc-shell";
        final Path state = context.paths().tasks().containerState(container);
        new TaskRunRecords(context)
                .started(container, "uc", null, java.util.Map.of(), "preview", null, "");
        RunLimit.started(
                state,
                30,
                java.time.Instant.now().minusSeconds(60),
                GONE_WAITER,
                new RunLimit.Run("aaaa", MachineBoot.current(), true));
        RunLimit.client(state, "aaaa", GONE_WAITER);
        final RunSettling settling =
                new RunSettling(
                        context,
                        line -> {},
                        java.time.Instant::now,
                        RunLimit.Waiter::alive,
                        MachineBoot::current,
                        new AgentEnding(
                                new org.fuin.porelo.runtime.Podman(runner),
                                java.time.Clock.systemUTC(),
                                (agent, lines) -> null));

        runner.answering(" top ", NO_AGENT_RUNS + "/usr/local/bin/preview -p do the work\n");
        assertThat(settling.settle(container, true)).as("its agent goes on").isFalse();

        runner.answering(" top ", NO_AGENT_RUNS);
        assertThat(settling.settle(container, true)).as("nothing of it runs").isTrue();
        assertThat(workRecord(context))
                .as("nobody saw how it ended, and its log does not say")
                .containsEntry("end", "stopped");
    }

    @Test
    void aScriptsStartOnARunningTaskSaysItRunsAndEndsAsBefore(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        existing(RUNNING_SHELL);

        assertThat(startAt(context, false, "-p", projectFile(dir, MINIMAL)))
                .as("said: %s", err)
                .isEqualTo(65);
        assertThat(err.toString())
                .contains("porelo-uc-shell is already running")
                .contains("porelo task attach porelo-uc-shell");
        assertThat(execCalls).isEmpty();
    }

    @Test
    void aStartOnARunningTaskWithHooksAnUpgradeLeftBehindStillFindsItRunning(@TempDir Path dir)
            throws IOException {

        // Hooks to repair hid the task from the start, which went on to make it again beside the
        // one running: a second broker took over its records, and the create that failed on the
        // taken name then stopped the running task.
        final PoreloContext context = context(dir, true);
        existing(RUNNING_SHELL);
        final Path descriptor =
                dir.resolve("config/containers/oci/hooks.d/porelo-hook-nft-poststop.json");
        Files.writeString(descriptor, "{\"version\":\"1.0.0\",\"hook\":{}}");

        assertThat(startAt(context, false, "-p", projectFile(dir, MINIMAL)))
                .as("said: %s", err)
                .isEqualTo(65);
        assertThat(err.toString()).contains("porelo-uc-shell is already running");
        assertThat(runner.lines())
                .as("nothing is made for it again: %s", runner.lines())
                .noneMatch(line -> line.contains("podman create"))
                .noneMatch(line -> line.contains("podman stop"));
        assertThat(Files.readString(descriptor))
                .as("and its hooks are brought up to date all the same")
                .contains("porelo-hook-nft");
    }

    @Test
    void startingATaskWithoutNamingARepositoryIsRefused(@TempDir Path dir) throws IOException {

        final CommandLine cmd = PoreloCli.commandLine(context(dir, true));
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        // No --repository, and the project has exactly one. Porelo still does not pick: a project
        // that grew a second repository would otherwise silently change what this command does.
        final int code =
                cmd.execute(
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "--detach",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).isEqualTo(64);
        // And the refusal is one somebody can act on without opening the file.
        assertThat(err.toString()).contains("--repository").contains("uc");
        // Unnamed, the task has no name yet: a hint that put one in suggested 'shell', a name
        // nobody chose.
        assertThat(err.toString()).doesNotContain("task start shell");
    }

    @Test
    void anUnnamedStartIsNamedAfterItsRepositoryAndSaysSo(@TempDir Path dir) throws IOException {

        final CommandLine cmd = PoreloCli.commandLine(context(dir, true));
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        cmd.execute(
                "task",
                "start",
                "--attach",
                "shell",
                "--detach",
                "-p",
                projectFile(dir, MINIMAL),
                "--repository",
                "uc");

        assertThat(out.toString()).contains("task           uc - named after its repository");
        assertThat(String.join("\n", runner.lines()))
                .contains("porelo-uc_uc")
                .doesNotContain("porelo-uc_shell");
    }

    /**
     * A person with no organization and nothing to follow still starts an offline project: the file
     * written in its place is the whole registration, so losing this would leave them no way in.
     */
    @Test
    void anOfflineProjectWrittenInItsPlaceStartsByItsName(@TempDir Path dir) throws IOException {

        final PoreloContext context = previewContext(dir);
        final Path file = context.paths().projects().defaultProjectFile("off");
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                """
                project:
                  name: "off"
                  security_class: "offline"
                image:
                  from: "ubuntu:24.04"
                """);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        "off",
                        "--repository",
                        "off",
                        "--dry-run");

        assertThat(code).as(err.toString()).isZero();
        assertThat(out.toString()).contains("security class offline");
    }

    @Test
    void aDryRunNamesTheAgentFoundSignedInAndWhere(@TempDir Path dir) throws IOException {

        final PoreloContext context = twoAgentsOneSignedIn(dir);

        final int code =
                execute(context, "task", "start", "-p", projectFile(dir, MINIMAL), "--dry-run");

        assertThat(code).as(err.toString()).isZero();
        assertThat(out.toString())
                .contains("agent second, provider beta (subscription), found in /home/x/.tool/in");
    }

    @Test
    void aDryRunNamesAnAgentSignedInThroughTheVault(@TempDir Path dir) throws IOException {

        // Prevents the start saying "not found signed in" of an agent the vault's credential
        // serves.
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.fuin.porelo.vault.KernelKeyring.available(), "no kernel keyring here");
        final PoreloContext context = previewContext(dir, true);
        AgentChoiceTest.provider(context, "alpha", "spoken");
        AgentChoiceTest.installed(context, "only", AgentChoiceTest.NOT_SIGNED_IN);
        final org.fuin.porelo.vault.KernelKeyring keyring =
                AgentChoiceTest.openVault(
                        context,
                        java.util.Map.of(
                                "alpha", org.fuin.porelo.vault.VaultEntry.of("made-up-value")));

        try {
            final int code =
                    execute(context, "task", "start", "-p", projectFile(dir, MINIMAL), "--dry-run");

            assertThat(code).as(err.toString()).isZero();
            assertThat(out.toString())
                    .as("the chosen agent's line names the vault and its provider")
                    .contains("agent only, signed in through the Porelo-Vault to alpha");
        } finally {
            keyring.forget();
        }
    }

    @Test
    void aDryRunSettlesTheModelForTheProviderTheAgentWasFoundSignedInTo(@TempDir Path dir)
            throws IOException {

        // Settled for the agent's default provider instead, a dry run would promise a start the
        // start then refuses.
        final PoreloContext context = twoAgentsOneSignedIn(dir);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL + "providers:\n  beta:\n    model: \"model-a\"\n"),
                        "--dry-run");

        assertThat(code)
                .as("beta's model, for an agent that takes none, is refused: %s", err)
                .isEqualTo(2);
    }

    @Test
    void aStartWithoutTheCredentialNamesTheImportForTheProviderFound(@TempDir Path dir)
            throws IOException {

        // Named under another provider, the import would store what the task then does not find.
        final PoreloContext context = twoAgentsOneSignedIn(dir);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--prompt",
                        "work");

        assertThat(code).as(out + "\n" + err).isEqualTo(69);
        assertThat(out.toString()).contains("agent second, provider beta");
        assertThat(err.toString()).contains("porelo vault import second --provider beta");
    }

    @Test
    void anAgentAPersonPicksIsSaidWithTheProviderFoundForIt(@TempDir Path dir) throws IOException {

        // They picked the agent; the provider its finding brings may not be its default.
        final PoreloContext context = previewContext(dir, true);
        AgentChoiceTest.provider(context, "alpha", "spoken");
        AgentChoiceTest.provider(context, "beta", "spoken");
        AgentChoiceTest.installed(context, "first", AgentChoiceTest.SIGNED_IN_BETA);
        AgentChoiceTest.installed(context, "second", "SIGNED_IN,true,alpha,API_KEY,/home/x/a");
        projectFile(dir, MINIMAL);
        final PrintWriter said = new PrintWriter(err, true);

        final LaunchRequest launchRequest =
                LaunchRequest.builder()
                        .task("t")
                        .projectFile(dir.resolve("project.yml"))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("prompt")
                        .keep(true)
                        .mode(org.fuin.porelo.wire.TaskMode.AGENT)
                        .prompt("work")
                        .minutes(60)
                        .repository("uc")
                        .build();
        new TaskLaunch(
                        context,
                        launchRequest,
                        new StartSteps(step -> {}, said),
                        LaunchOptions.builder(launchRequest)
                                .offering(new Offer(question -> "1", false, false, said))
                                .build())
                .launch(new PrintedNotices(new PrintWriter(out, true), said), running -> 0)
                .exitCode();

        assertThat(out.toString()).as(err.toString()).contains("agent first, provider beta");
    }

    @Test
    void aDryRunNeedsNoRepositoryBecauseItStartsNothing(@TempDir Path dir) throws IOException {

        // The refusal protects against starting a task on a guessed repository; a dry run starts
        // nothing. What it reports without one is the project-level plan - the project's own block,
        // which is true of every repository because a repository only ever ADDS to it.
        final CommandLine cmd = PoreloCli.commandLine(context(dir, true));
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        final int code =
                cmd.execute("task", "start", "-p", projectFile(dir, TWO_REPOSITORIES), "--dry-run");

        assertThat(code).isZero();
        // And it says which plan this is, or a project-level answer reads as a task's.
        assertThat(out.toString()).contains("every repository");
    }

    @Test
    void namingARepositoryTheProjectDoesNotHaveIsRefusedByName(@TempDir Path dir)
            throws IOException {

        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--repository",
                        "nowhere",
                        "--dry-run");

        assertThat(code).isEqualTo(64);
        assertThat(err.toString()).contains("nowhere").contains("uc");
    }

    @Test
    void eachValueIsSettledFromTheWaysItWasGivenAndShownWithItsOrigin(@TempDir Path dir)
            throws IOException {

        // The command line wins over a file, a file over the shell, the shell over a default.
        final Path file = dir.resolve("values.yml");
        Files.writeString(file, "ticket: FILE-1\nlabel: from-the-file\n");
        final int code =
                execute(
                        context(dir, true, name -> "TASK_TICKET".equals(name) ? "ENV-1" : null),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_PARAMETERS),
                        "--set-env",
                        "--set-file",
                        file.toString(),
                        "--set",
                        "ticket=CLI-1",
                        "--dry-run");

        assertThat(code).as(err.toString()).isZero();
        assertThat(out.toString())
                .contains("value          type=feature (default)")
                .contains("value          ticket=CLI-1 (command line)")
                .contains("value          label=from-the-file (file " + file + ")");
    }

    // Harm: a value read from the shell by a bare --set is recorded as typed on the command line,
    // so the record and the guide give the wrong source for where a branch's ticket came from.
    @Test
    void aBareSetTakesTheValueFromTheShellAndSaysItCameFromTheEnvironment(@TempDir Path dir)
            throws IOException {
        final int code =
                execute(
                        context(dir, true, name -> "TASK_TICKET".equals(name) ? "CD-34" : null),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_PARAMETERS),
                        "--set",
                        "ticket",
                        "--dry-run");

        assertThat(code).as(err.toString()).isZero();
        assertThat(out.toString())
                .contains("value          ticket=CD-34 (environment)")
                .doesNotContain("(command line)");
    }

    @Test
    void aSetFileListIsTakenEntryByEntryAndOneThatIsNoStringIsRefused(@TempDir Path dir)
            throws IOException {
        final Path good = dir.resolve("good.yml");
        Files.writeString(good, "CUSTOMER: [acme, globex]\n");
        final Path bad = dir.resolve("bad.yml");
        Files.writeString(bad, "CUSTOMER: [acme, 7]\n");
        final PoreloContext context = context(dir, true);

        final int ok =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_LIST),
                        "--set-file",
                        good.toString(),
                        "--dry-run");

        assertThat(ok).as(err.toString()).isZero();
        assertThat(out.toString()).contains("value          CUSTOMER=acme,globex (file " + good);

        out.getBuffer().setLength(0);
        err.getBuffer().setLength(0);
        final int refused =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_LIST),
                        "--set-file",
                        bad.toString(),
                        "--dry-run");

        assertThat(refused).isEqualTo(64);
        assertThat(err.toString()).contains("an entry of 'CUSTOMER' is not a string");
    }

    // Harm: a value given twice for a parameter that takes one is read as the first, or as both, so
    // a task is named and branched from a value the person had already replaced.
    @Test
    void aParameterThatIsNoListKeepsTheLastValueGivenAndAListKeepsAll(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);

        final int single =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_PARAMETERS),
                        "--set",
                        "ticket=AB-1",
                        "--set",
                        "ticket=CD-2",
                        "--dry-run");

        assertThat(single).as(err.toString()).isZero();
        assertThat(out.toString())
                .contains("value          ticket=CD-2 (command line)")
                .doesNotContain("AB-1");

        out.getBuffer().setLength(0);
        final int list =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_LIST),
                        "--set",
                        "CUSTOMER=acme",
                        "--set",
                        "CUSTOMER=globex",
                        "--dry-run");

        assertThat(list).as(err.toString()).isZero();
        assertThat(out.toString()).contains("value          CUSTOMER=acme,globex (command line)");
    }

    // Harm: a list's values reach the task in some other shape than the one its guide and the
    // gate's trailers are made from, so the task reads one value where it was given two.
    @Test
    void aListParametersValuesReachTheTasksVariableJoinedByNewlinesAndItsGuideShowsOneLineEach(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "--detach",
                "-p",
                projectFile(dir, WITH_LIST),
                "--set",
                "CUSTOMER=acme",
                "--set",
                "CUSTOMER=globex");

        assertThat(runner.only("create").environment())
                .containsEntry("PORELO_PARAM_CUSTOMER", "acme\nglobex");
        final String guide =
                Files.readString(new TaskGuide(context.paths(), "porelo-uc_shell").file());
        assertThat(guide)
                .contains("- `CUSTOMER`, in `$PORELO_PARAM_CUSTOMER`, one value per line:")
                .contains("  - `acme`\n")
                .contains("  - `globex`\n");
    }

    // Harm: a value holding a line break, given to a list, splits into two values at the task's
    // variable and one of them is a trailer nobody asked for.
    @Test
    void aListValueHoldingANewlineIsRefusedAsAControlCharacter(@TempDir Path dir)
            throws IOException {
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_LIST),
                        "--set",
                        "CUSTOMER=a\nb",
                        "--dry-run");

        assertThat(code).isEqualTo(64);
        assertThat(err.toString()).contains("control character");
    }

    @Test
    void aTasksBranchIsMadeByTheProjectsSchemeAndShownBeforeAnythingExists(@TempDir Path dir)
            throws IOException {
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_BRANCH),
                        "--set",
                        "type=bugfix",
                        "--dry-run");

        assertThat(code).as(err.toString()).isZero();
        assertThat(out.toString()).contains("branch         bugfix/porelo/shell");
    }

    @Test
    void aProjectWithoutABlockNamesItsTasksBranchAsToday(@TempDir Path dir) throws IOException {
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_PARAMETERS),
                        "--dry-run");

        assertThat(code).as(err.toString()).isZero();
        assertThat(out.toString()).contains("branch         porelo/shell");
    }

    @Test
    void aBranchThePatternRefusesCreatesNothing(@TempDir Path dir) throws IOException {
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_BRANCH),
                        "--branch",
                        "main");

        assertThat(code).isEqualTo(64);
        assertThat(err.toString())
                .contains("'main' is not one the project's branch.pattern")
                .contains("nothing was created");
        assertThat(runner.invocations())
                .as("no container made")
                .noneMatch(command -> command.arguments().contains("create"));
    }

    @Test
    void aTaskRecordsItsBranchAndABranchAnotherTaskHoldsIsRefused(@TempDir Path dir)
            throws IOException {

        // Two tasks of one repository on one branch would pass their work on onto one, and one
        // would move the other's.
        final PoreloContext context = context(dir, true);
        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "--detach",
                "-p",
                projectFile(dir, WITH_BRANCH),
                "--set",
                "type=bugfix");
        assertThat(
                        Files.readString(
                                dir.resolve("state/porelo/tasks/porelo-uc_shell")
                                        .resolve(org.fuin.porelo.wire.TaskProfile.FILE)))
                .contains("\"forgeBranch\":\"bugfix/porelo/shell\"");

        runner.answering(
                "ps", "porelo-uc_shell\tUp 4 minutes\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        err.getBuffer().setLength(0);
        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "other",
                        "--attach",
                        "shell",
                        "--detach",
                        "-p",
                        projectFile(dir, WITH_BRANCH),
                        "--branch",
                        "bugfix/porelo/shell");

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString()).contains("porelo-uc_shell's already");
    }

    @Test
    void aValueTheDeclarationDoesNotAllowCreatesNothing(@TempDir Path dir) throws IOException {

        // Refused before anything exists: no container, no state, no gate.
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_PARAMETERS),
                        "--set",
                        "type=hotfix");

        assertThat(code).isEqualTo(64);
        assertThat(err.toString()).contains("[feature, bugfix]").contains("nothing was created");
        assertThat(runner.invocations())
                .as("no container made")
                .noneMatch(command -> command.arguments().contains("create"));
    }

    @Test
    void aStoppedTaskBroughtBackKeepsItsValuesAndRefusesNewOnes(@TempDir Path dir)
            throws IOException {

        // Its environment and record were fixed when it was created; a value handed in now would
        // change neither and look applied.
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, WITH_PARAMETERS),
                        "--set",
                        "type=bugfix");

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString()).contains("stay as they were");
    }

    @Test
    void aStoppedTaskBroughtBackKeepsItsBranchAndRefusesANewOne(@TempDir Path dir)
            throws IOException {

        // Its branch was settled and recorded when it was created; a new one would change
        // nothing and look applied.
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, WITH_BRANCH),
                        "--branch",
                        "fix/porelo/other");

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString()).contains("stays as it was");
    }

    @ParameterizedTest
    @ValueSource(strings = {"--stop-on-exit", "--end-with-agent"})
    void aStoppedTaskBroughtBackKeepsItsSessionEndChoices(final String option, @TempDir Path dir)
            throws IOException {

        // Its session end was chosen when it was made; a choice given now would look applied.
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        final int code =
                execute(context, "task", "start", "shell", "-p", projectFile(dir, MINIMAL), option);

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString()).contains("keeps the session end choices it was started with");
        assertThat(runner.lines())
                .as("nothing is resumed for a choice it would not take")
                .noneMatch(line -> line.contains("podman start"));
    }

    @ParameterizedTest
    @CsvSource({
        // What its start recorded, and what a later start asks for beside it.
        "'', --end-when-settled",
        "stop, --end-when-settled --rm",
        "stop, --rm",
        "remove, --end-when-settled"
    })
    void aStoppedTaskBroughtBackKeepsWhatBecomesOfItOnceSettled(
            final String recorded, final String asked, @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordWhenSettled(context, recorded);
        final java.util.List<String> arguments =
                new ArrayList<>(List.of("task", "start", "shell", "-p", projectFile(dir, MINIMAL)));
        arguments.addAll(List.of(asked.split(" ")));
        previewAgent(context, "preview");

        final int code = execute(context, arguments.toArray(String[]::new));

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString())
                .contains("--end-when-settled", "as it was started")
                .contains("give a new task name");
        assertThat(runner.lines())
                .as("nothing is resumed for a choice it would not take")
                .noneMatch(line -> line.contains("podman start"));
    }

    // Harm: the task runs on for good, since only the daemon would ever end it.
    @Test
    void aTaskThatEndsWhenSettledIsNotStartedWithoutADaemon(@TempDir Path dir) throws IOException {
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--end-when-settled",
                        "--rm",
                        "--agent",
                        "preview",
                        "--prompt",
                        "echo marker",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as(err.toString()).isEqualTo(69);
        assertThat(err.toString()).contains("porelod does not answer", "--end-when-settled");
        assertThat(runner.lines())
                .as("nothing is made")
                .noneMatch(line -> line.startsWith("podman create "));
    }

    @Test
    void aStoppedTaskThatEndsWhenSettledIsNotBroughtBackWithoutADaemon(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordWhenSettled(context, "stop");

        final int code =
                execute(context, "task", "start", "shell", "-p", projectFile(dir, MINIMAL));

        assertThat(code).as(err.toString()).isEqualTo(69);
        assertThat(err.toString()).contains("porelod does not answer", "--end-when-settled");
        assertThat(runner.lines())
                .as("it stays stopped")
                .noneMatch(line -> line.contains("podman start"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"--stop-on-exit", "--end-with-agent", "--attach shell", "--no-agent"})
    void endingWhenSettledIsRefusedBesideWhatEndsTheSessionOrHasNoAgent(
            final String beside, @TempDir Path dir) throws IOException {
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");
        final java.util.List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "--end-when-settled",
                                "-p",
                                projectFile(dir, MINIMAL)));
        arguments.addAll(List.of(beside.split(" ")));

        final int code = execute(context, arguments.toArray(String[]::new));

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString()).contains("--end-when-settled");
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman create "));
    }

    @Test
    void aStoppedTaskBroughtBackKeepsItsSubagentsAndRefusesANewNumber(@TempDir Path dir)
            throws IOException {

        // Its agent was set up for its number when it was created; a new one would change nothing
        // and look applied.
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--subagents",
                        "2");

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString())
                .as("a task that recorded no number was told none")
                .contains("was started with --subagents 0");
        assertThat(runner.lines())
                .as("nothing is resumed for a number it would not take")
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aNewTaskRecordsItsNumberForAStartThatContinuesIt(@TempDir Path dir) throws IOException {

        // A continuation hands its agent the number from the record; one never written is none.
        final PoreloContext context = countingContext(dir);

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--subagents",
                        "2");

        assertThat(started).as("started: %s", err).isZero();
        assertThat(
                        org.fuin.porelo.wire.TaskProfile.readFrom(
                                        context.paths().tasks().containerState("porelo-uc_shell"))
                                .subagents())
                .as("its record keeps the number")
                .isEqualTo(2);
        assertThat(
                        Files.readString(
                                context.paths().xdg().data().resolve("adapters/preview.yaml.told")))
                .as("its agent's setup is told the number, attended as it starts")
                .isEqualTo("2");
    }

    @Test
    void aNewTasksStartBuildsTheRecordOfItsAgentsBinaryIntoAnImageBuiltBeforeIt(@TempDir Path dir)
            throws IOException {

        // An image built before the record existed is still the project's: a start that reused it
        // as it was refused every new task with nothing a person could do but rebuild by hand.
        final PoreloContext context = countingContext(dir);

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("started: %s", err).isZero();
        final List<String> builds =
                runner.lines().stream().filter(line -> line.contains(" build ")).toList();
        assertThat(builds)
                .as("every start builds, the cache keeping what did not change")
                .isNotEmpty()
                .noneMatch(line -> line.contains("--no-cache"));
        final Path containerfile;
        try (var tree = Files.walk(dir)) {
            containerfile =
                    tree.filter(path -> path.getFileName().toString().equals("Containerfile"))
                            .findFirst()
                            .orElseThrow();
        }
        assertThat(Files.readString(containerfile))
                .as("the build it runs records the agent's binary, a layer the old image lacks")
                .contains("command -v 'preview'")
                .contains(org.fuin.porelo.runtime.PinnedBinary.RECORDS + "/preview");
    }

    @Test
    void aTasksImageCarriesPorelosOneCommitHookNamedInItsSystemGitConfiguration(@TempDir Path dir)
            throws IOException {
        final PoreloContext context =
                countingContext(
                        dir,
                        "commit_trailer:\n"
                                + "  arguments: [\"/usr/local/bin/preview-trailer\", \"it's one\"]\n");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("started: %s", err).isZero();
        final Path containerfile;
        try (var tree = Files.walk(dir)) {
            containerfile =
                    tree.filter(path -> path.getFileName().toString().equals("Containerfile"))
                            .findFirst()
                            .orElseThrow();
        }
        assertThat(Files.readString(containerfile))
                .as("the hook is written where only root writes, and git is told to run it")
                .contains("> " + org.fuin.porelo.runtime.CommitHook.HOOK)
                .contains(
                        "git config --system core.hooksPath "
                                + org.fuin.porelo.runtime.CommitHook.DIRECTORY)
                .as("the agent's command is written one quoted word a line, as it named it")
                .contains(
                        "printf '%s\\n' '/usr/local/bin/preview-trailer' 'it'\\''s one' > "
                                + org.fuin.porelo.runtime.CommitHook.TRAILER_COMMAND);
    }

    @Test
    void aTaskStartedByAnotherRecordsItsParentAndTheLogSaysWhoStartedIt(@TempDir Path dir)
            throws IOException {

        // A start through a task's MCP endpoint names that task: its stop takes only its own, and
        // the event log shows who started what.
        final PoreloContext context = countingContext(dir);
        projectFile(dir, MINIMAL);
        final PrintWriter said = new PrintWriter(err, true);

        final int code =
                new TaskLaunch(
                                context,
                                LaunchRequest.builder()
                                        .task("shell")
                                        .projectFile(dir.resolve("project.yml"))
                                        .agentName("preview")
                                        .providerName(null)
                                        .credentialType(null)
                                        .tokenHours(8)
                                        .upstream(null)
                                        .noGate(true)
                                        .dryRun(false)
                                        .clearance("prompt")
                                        .keep(true)
                                        .minutes(60)
                                        .parent("porelo-uc-lead")
                                        .build(),
                                new StartSteps(step -> {}, said))
                        .launch(new PrintedNotices(new PrintWriter(out, true), said), running -> 0)
                        .exitCode();

        assertThat(code).as("started: %s", err).isZero();
        assertThat(
                        org.fuin.porelo.wire.TaskProfile.readFrom(
                                        context.paths().tasks().containerState("porelo-uc_shell"))
                                .parent())
                .as("its record names the task that started it")
                .isEqualTo("porelo-uc-lead");
        assertThat(EventLog.of(context).entries(null))
                .as("the log says who started it")
                .anySatisfy(
                        event -> {
                            assertThat(event.get("kind")).isEqualTo(EventLog.STARTED);
                            assertThat(event.get("task")).isEqualTo("porelo-uc_shell");
                            assertThat(event.get("project")).isEqualTo("uc");
                            assertThat(String.valueOf(event.get("detail")))
                                    .contains("porelo-uc-lead");
                        });
    }

    @Test
    void aStartGivenNoNameRecordsNoneSoItIsShownByItsShortName(@TempDir Path dir)
            throws IOException {
        // A default recorded as a person's name would show every task as chosen by somebody.
        final PoreloContext context = countingContext(dir);
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        // Not through execute, which names every start 'shell'.
        final int started =
                cmd.execute(
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--repository",
                        "uc",
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("started: %s", err).isZero();
        assertThat(
                        org.fuin.porelo.wire.TaskProfile.readFrom(
                                        context.paths().tasks().containerState("porelo-uc_uc"))
                                .named())
                .as("named after its repository by nobody, so its record names nothing")
                .isNull();
    }

    @Test
    void aStartGivenANameRecordsItAsThePersonGaveIt(@TempDir Path dir) throws IOException {
        // The name a person typed is what every client shows; lost, the row falls back to another.
        final PoreloContext context = countingContext(dir);

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "fix",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("started: %s", err).isZero();
        assertThat(
                        org.fuin.porelo.wire.TaskProfile.readFrom(
                                        context.paths().tasks().containerState("porelo-uc_fix"))
                                .named())
                .as("its record keeps the name the person gave")
                .isEqualTo("fix");
    }

    @Test
    void aStartWhoseProbeReachedTheHostIsRefusedItsTaskRemovedAndNoSessionStarted(@TempDir Path dir)
            throws IOException {
        final java.util.List<String> probed = new java.util.ArrayList<>();
        final PoreloContext context =
                countingContext(dir)
                        .withRuntimes(
                                org.fuin.porelo.runtime.TestRuntimes.probing(
                                        (container, target, listening) -> {
                                            probed.add(container);
                                            return new org.fuin.porelo.runtime.container.ProbeResult
                                                    .Open(
                                                    "169.254.1.2:41234, a port no rule opens");
                                        }));

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("refused: %s", err).isEqualTo(69);
        assertThat(probed).as("probed once, in the task it made").hasSize(1);
        assertThat(err.toString())
                .as("the line names what was reached")
                .contains("network block of " + probed.get(0) + " does not hold")
                .contains("169.254.1.2:41234");
        assertThat(runner.lines())
                .as("the task it made is removed, not kept: %s", runner.lines())
                .anyMatch(line -> line.startsWith("podman rm "));
        assertThat(err.toString()).doesNotContain("kept      ");
        assertThat(execCalls).as("no agent's session came up").isEmpty();
    }

    @Test
    void aStartWhoseForwarderDoesNotComeUpIsRefusedAndItsTaskRemoved(@TempDir Path dir)
            throws IOException {
        // Harm: a task nobody worked in is kept, and offered for a start that fails as this one.
        final PoreloContext context =
                countingContext(dir)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.withoutForwarder());

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("refused: %s", err).isEqualTo(70);
        assertThat(err.toString()).contains("install the package socat");
        assertThat(runner.lines())
                .as("the task it made is removed, not kept: %s", runner.lines())
                .anyMatch(line -> line.startsWith("podman rm "));
        assertThat(out.toString() + err).doesNotContain("kept      ");
        assertThat(execCalls).as("no agent's session came up").isEmpty();
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "RootlessNetworkCmd, slirp4netns, slirp4netns, true",
        "RootlessNetworkCmd, slirp4netns, slirp4netns, false",
        "cat /etc/hosts, 10.1.0.194 host.containers.internal, 10.1.0.194, true",
        "cat /etc/hosts, 10.1.0.194 host.containers.internal, 10.1.0.194, false"
    })
    void aMachineWithoutPastasMappingRefusesAStartNamesThePackageAndMakesNothing(
            final String asked,
            final String answer,
            final String named,
            final boolean gated,
            @TempDir Path dir)
            throws IOException {
        // Harm: a task whose gate listens on this machine's network, or that never reaches it.
        final PoreloContext context = countingContext(dir);
        runner.answering(asked, answer);
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "-p",
                                projectFile(dir, MINIMAL),
                                "--agent",
                                "preview"));
        if (!gated) {
            arguments.add("--no-gate");
        }

        final int started = execute(context, arguments.toArray(String[]::new));

        assertThat(started).as("refused: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .contains(named, "package passt")
                .doesNotContain("bound to every interface");
        assertThat(runner.lines())
                .as("nothing of the task was made")
                .noneMatch(line -> line.startsWith("podman create"))
                .noneMatch(line -> line.contains("podman start"));
        assertThat(context.paths().tasks().containerState("porelo-uc_shell"))
                .as("no state, so no helper of it runs or listens")
                .doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void anImageMadeForAnotherProcessorRefusesAStartAndBuildsNothing(
            final boolean copied, @TempDir Path dir) throws IOException {
        // Harm: an agent and tools fetched for the wrong processor, on an image that cannot run, or
        // runs in an emulation.
        final PoreloContext context = countingContext(dir);
        final boolean arm = List.of("aarch64", "arm64").contains(System.getProperty("os.arch"));
        final String image = copied ? COPIED_IMAGE : "ubuntu:24.04";
        runner.answering("{{.Architecture}} " + image, (arm ? "amd64" : "arm64") + "\n");
        final String project =
                projectFile(
                        dir,
                        MINIMAL + "  run: |\n    COPY --from=" + COPIED_IMAGE + " /tool /tool\n");

        final int started = execute(context, "task", "start", "-p", project, "--agent", "preview");

        assertThat(started).as("refused: %s", err).isEqualTo(69);
        assertThat(err.toString().lines())
                .containsExactly(
                        "porelo: the image "
                                + image
                                + " is made for "
                                + (arm ? "amd64" : "arm64")
                                + ", and this machine is "
                                + (arm ? "arm64" : "amd64"));
        assertThat(runner.lines())
                .as("nothing is built, no container is made, and none ran the base image")
                .noneMatch(line -> line.startsWith("podman build") && line.contains("--tag"))
                .noneMatch(line -> line.startsWith("podman create"))
                .noneMatch(line -> !copied && line.startsWith("podman run"));
        assertThat(context.paths().tasks().containerState("porelo-uc_shell"))
                .as("nothing of the task is left")
                .doesNotExist();
    }

    @Test
    void aStartWhoseLoadedRulesDifferIsStoppedKeptAndRefusedBeforeAnyHelperServesItsAgent(
            @TempDir Path dir) throws IOException {
        final PoreloContext base = countingContext(dir);
        final Path states = base.paths().tasks().containerState("porelo-uc_shell").getParent();
        final org.fuin.porelo.shield.recording.RecordingEnforcement enforcement =
                new org.fuin.porelo.shield.recording.RecordingEnforcement(states);
        enforcement.differences = List.of("not decided: ip daddr 0.0.0.0/0 accept");
        final PoreloContext context = base.withEnforcement(any -> enforcement);

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("refused: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .as("each difference on a line of its own, and what to do")
                .contains(
                        "the egress rules loaded in porelo-uc_shell differ: not decided: ip daddr"
                                + " 0.0.0.0/0 accept")
                .contains("porelo doctor");
        assertThat(out.toString())
                .as("kept, stopped, for a look: %s", out)
                .contains("kept      porelo-uc_shell - it failed");
        assertThat(runner.lines())
                .as("stopped and kept, never removed: %s", runner.lines())
                .anyMatch(line -> line.contains("podman stop"))
                .noneMatch(line -> line.startsWith("podman rm "));
        assertThat(enforcement.calls)
                .as("compared with what this start prepared, before the probe")
                .contains("verify porelo-uc_shell")
                .noneMatch(call -> call.startsWith("probe"));
        assertThat(
                        TaskHelpers.readFrom(
                                        context.paths().tasks().containerState("porelo-uc_shell"))
                                .helpers())
                .as("no helper after the container's start was started")
                .noneMatch(helper -> TaskHelpers.AFTER.equals(helper.phase()));
        assertThat(
                        Files.readString(
                                context.paths()
                                        .tasks()
                                        .containerState("porelo-uc_shell")
                                        .resolve("hooks.log")))
                .contains("not decided: ip daddr 0.0.0.0/0 accept");
        assertThat(execCalls).as("no agent's session came up").isEmpty();
    }

    @Test
    void aGatedStartWhoseLoadedRulesDifferStartsNoGateNoMcpNoWatcherAndEntersNothingFirst(
            @TempDir Path dir) throws IOException {
        // With a gate, as most starts are: refused before its gate, its MCP endpoint and its
        // clearance watcher, and before anything went into the task - its screen writer went in
        // before the comparison, while a resume compared first.
        final PoreloContext base = countingContext(dir);
        final org.fuin.porelo.shield.recording.RecordingEnforcement enforcement =
                new org.fuin.porelo.shield.recording.RecordingEnforcement(
                        base.paths().tasks().containerState("porelo-uc_shell").getParent());
        enforcement.differences = List.of("not decided: ip daddr 0.0.0.0/0 accept");
        final PoreloContext context = base.withEnforcement(any -> enforcement);
        // Every helper this build's porelo is asked to run, by its arguments, each a stand-in.
        final Path directory = Files.createDirectories(dir.resolve("helpers"));
        final Path asked = dir.resolve("helpers.asked");
        final Path helpers = directory.resolve("porelo");
        Files.writeString(
                helpers,
                "#!/bin/sh\nprintf '%s\\n' \"$*\" >> "
                        + shellArgument(asked.toString())
                        + "\n"
                        + OwnPorelo.watcher(HelperStandIn.registry(directory), true)
                        + HelperStandIn.lines(HelperStandIn.registry(directory), true));
        Files.setPosixFilePermissions(
                helpers, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        // What goes into the container, in the order it went.
        final Path said = dir.resolve("podman.said");
        final Path podman = dir.resolve("logging-podman");
        Files.writeString(
                podman,
                "#!/bin/sh\nprintf '%s\\n' \"$*\" >> " + shellArgument(said.toString()) + "\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        final int started;
        try {
            started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview");
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(directory);
        }

        assertThat(started).as("refused: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .contains(
                        "the egress rules loaded in porelo-uc_shell differ: not decided: ip daddr"
                                + " 0.0.0.0/0 accept");
        assertThat(enforcement.calls).contains("verify porelo-uc_shell");
        final List<String> helpersAsked =
                Files.exists(asked) ? Files.readAllLines(asked) : List.of();
        assertThat(helpersAsked)
                .as("no gate and no clearance watcher was asked for: %s", helpersAsked)
                .noneMatch(
                        line -> line.startsWith("gate serve") || line.startsWith("shield watch"));
        assertThat(
                        TaskHelpers.readFrom(
                                        context.paths().tasks().containerState("porelo-uc_shell"))
                                .helpers())
                .as("no gate, MCP endpoint or clearance watcher was recorded as started")
                .noneMatch(helper -> TaskHelpers.AFTER.equals(helper.phase()))
                .noneMatch(helper -> List.of("gate", "mcp", "watcher").contains(helper.name()));
        final List<String> entered = Files.exists(said) ? Files.readAllLines(said) : List.of();
        assertThat(entered)
                .as("nothing went into the task before its rules were compared: %s", entered)
                .noneMatch(line -> line.contains("display-message"));
    }

    @Test
    void aStartWhoseLoadedRulesAreThePreparedOnesGoesOnToTheProbe(@TempDir Path dir)
            throws IOException {
        final PoreloContext base = countingContext(dir);
        final org.fuin.porelo.shield.recording.RecordingEnforcement enforcement =
                new org.fuin.porelo.shield.recording.RecordingEnforcement(
                        base.paths().tasks().containerState("porelo-uc_shell").getParent());
        final PoreloContext context = base.withEnforcement(any -> enforcement);

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("started: %s", err).isZero();
        assertThat(enforcement.calls)
                .containsSubsequence("verify porelo-uc_shell", "probe porelo-uc_shell");
    }

    @Test
    void aStartWhoseProbeShowedNothingIsRefusedAsUnreadable(@TempDir Path dir) throws IOException {
        final PoreloContext context =
                countingContext(dir)
                        .withRuntimes(
                                org.fuin.porelo.runtime.TestRuntimes.probing(
                                        (container, target, listening) ->
                                                new org.fuin.porelo.runtime.container.ProbeResult
                                                        .Unreadable(
                                                        "the probe did not end within 30 seconds")));

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("refused: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .contains("could not be shown to hold: the probe did not end within 30 seconds");
    }

    @Test
    void aTaskAPersonStartsRecordsNoParentAndNoStartedEvent(@TempDir Path dir) throws IOException {
        final PoreloContext context = countingContext(dir);

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("started: %s", err).isZero();
        assertThat(
                        org.fuin.porelo.wire.TaskProfile.readFrom(
                                        context.paths().tasks().containerState("porelo-uc_shell"))
                                .parent())
                .isNull();
        assertThat(EventLog.of(context).entries(null))
                .noneSatisfy(event -> assertThat(event.get("kind")).isEqualTo(EventLog.STARTED));
    }

    @Test
    void anAttendedTaskWhoseAgentSetupFailsIsNotStarted(@TempDir Path dir) throws IOException {

        // Attended, its agent hears its number only from its setup: run without it, it would start
        // as many subagents as its own default allows while the task said none.
        final PoreloContext context = countingContext(dir);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/preview.yaml.setup-fails"), "");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(saidBy(dir, started))
                .isEqualTo(
                        """
                exit 70
                err:
                porelo: could not prepare the agent's files: the setup broke
                porelo: preview is started attended and hears how many subagents it may run (none) only from these files, so the task is not started without them
                out:
                step      Reading the project and its source
                agent preview, named with --agent
                step      Checking the machine, the egress and the upstream
                task           shell
                project        uc
                repository     uc (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (uc))
                task image     porelo/uc
                subagents      none
                step      Opening the vault and the task's credentials
                agent     preview\s
                step      No conversation: the start named none, so the task works on its own
                step      Preparing and building the task's image
                reachable      agent.example.com          agent preview
                               raw.githubusercontent.com  refused on purpose by agent preview
                               ports 80 and 443; everything else is NXDOMAIN
                policy    <dir>/run/porelo/porelo-uc_shell/ruleset.nft
                resolver  <dir>/run/porelo/porelo-uc_shell/resolver.log (1 domains)
                sidecar   <dir>/run/porelo/porelo-uc_shell/sidecar.json
                waiting   podman build
                image     porelo/uc
                step      Creating and starting the container
                limits    8g memory, 4 cpus, 2048 processes, files handed in up to 64 MiB
                container porelo-uc_shell
                started   yes
                kept      porelo-uc_shell - it failed, so nothing was removed
                          look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                          - which offers to start it again -
                          discard with 'porelo task remove porelo-uc_shell'
                """);
        assertThat(execCalls).as("nobody is put into a task whose agent is not set up").isEmpty();
    }

    @Test
    void aKeptTaskWhoseAgentSetupFailsIsStoppedWithItsHelpers(@TempDir Path dir)
            throws IOException {

        // Kept, as every start without --rm is: left up, its container, broker, relay and gate ran
        // on while the start answered that it had failed. The helper stands for the broker, which
        // runs before the container does; its container runs too, so nothing reaps it as an
        // orphan.
        final PoreloContext context = countingContext(dir);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/preview.yaml.setup-fails"), "");
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        anEarlierAttemptOfTheTask(context);
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc_shell"));
        final Process helper = new ProcessBuilder("sleep", "60").start();
        try {
            org.fuin.porelo.wire.HelperPid.record(state.resolve("vault.pid"), helper.toHandle());

            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(started).as("refused: %s", err).isEqualTo(70);
            assertThat(helper.waitFor(5, java.util.concurrent.TimeUnit.SECONDS))
                    .as("its helper is stopped with it: %s", out)
                    .isTrue();
            assertThat(runner.lines())
                    .as("the container it started is stopped: %s", runner.lines())
                    .anyMatch(line -> line.contains("podman stop"));
            assertThat(out.toString())
                    .as("and kept, stopped, for a look: %s", out)
                    .contains("kept      porelo-uc_shell - it failed");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        } finally {
            helper.destroyForcibly();
        }
    }

    @Test
    void aTaskKeptAfterItsStartFailedIsRemovedAsTheStartSaysWithoutForce(@TempDir Path dir)
            throws IOException {

        // Stopped before its workspace was a checkout, nothing could say what it held, and the
        // removal its start named refused without --force: but nobody had worked in it yet.
        final PoreloContext context = countingContext(dir);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/preview.yaml.setup-fails"), "");
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");
        assertThat(started).as("refused: %s", err).isEqualTo(70);
        assertThat(out.toString())
                .as("kept, and named for removal: %s", out)
                .contains("discard with 'porelo task remove porelo-uc_shell'");
        runner.answering("{{.State.Pid}}", "0 a1b2c3d4e5f6");
        runner.answering("{{.State.Status}}", "exited");

        assertThat(new TaskControl(context).remove("porelo-uc_shell", false, false).outcome())
                .as("it is removed as it was named, held nothing")
                .isNotEqualTo(TaskControl.Outcome.NOTHING_KNOWS);
    }

    @Test
    void aStartThatFailedAfterItsStateWasMadeStillListsItsTaskWithTheCallersKey(@TempDir Path dir)
            throws IOException {

        // The caller that started it may die before it keeps what it started: listed again, the
        // task carries the key it was given, failed or not, and so does the copy a reboot reads.
        final PoreloContext context = countingContext(dir);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/preview.yaml.setup-fails"), "");
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--caller-key",
                        "offer-17");

        assertThat(started).as("failed: %s", err).isEqualTo(70);
        runner.answering(
                "ps",
                "porelo-uc_shell\tExited (0) 1 minute ago\t1788500000\t0\tuc\tguarded\tuc\t\t\n");
        final TaskInventory inventory = new TaskInventory(TaskInventory.Parts.of(context), null);
        assertThat(inventory.rows(inventory.tasks()))
                .singleElement()
                .satisfies(row -> assertThat(row).containsEntry("callerKey", "offer-17"));
        assertThat(
                        (java.util.Map<?, ?>)
                                org.fuin.porelo.contracts.base.Json.parse(
                                        Files.readString(
                                                context.paths()
                                                        .tasks()
                                                        .taskRecord("porelo-uc_shell")
                                                        .resolve(
                                                                org.fuin.porelo.wire.TaskProfile
                                                                        .FILE))))
                .as("saved where a reboot does not reach")
                .extracting(document -> document.get("callerKey"))
                .isEqualTo("offer-17");
    }

    @Test
    void aTaskKeptStoppedWhenItsContainerNeverRanCarriesTheCallersKeyAfterAReboot(@TempDir Path dir)
            throws IOException {

        // Made, but podman could not start it: the task is kept, stopped, and a caller that comes
        // back after the machine restarted must still find it by its key, or it starts another.
        final PoreloContext context = countingContext(dir);
        runner.failing("podman start ", 125, "Error: unable to start container: crun failed");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--caller-key",
                        "offer-17");

        assertThat(started).as("failed: %s", err).isNotZero();
        assertThat(out.toString()).as("kept: %s", out).contains("kept      porelo-uc_shell");
        // The reboot empties the runtime directory.
        try (java.util.stream.Stream<Path> paths =
                Files.walk(context.paths().tasks().containerState("porelo-uc_shell"))) {
            for (final Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
        runner.answering("ps", "porelo-uc_shell\tCreated\t1788500000\t0\tuc\tguarded\tuc\t\t\n");
        final TaskInventory inventory = new TaskInventory(TaskInventory.Parts.of(context), null);
        assertThat(inventory.rows(inventory.tasks()))
                .singleElement()
                .satisfies(row -> assertThat(row).containsEntry("callerKey", "offer-17"));
    }

    @Test
    void aStartRecordsTheConversationItNamedWhereARebootDoesNotReach(@TempDir Path dir)
            throws IOException {

        // Harm: the task comes back after a reboot outside the conversation it was started in.
        final PoreloContext context =
                countingContext(dir).asking(shown -> "test-passphrase".toCharArray());
        final String project = roomProject(context, dir);
        runner.failing("podman start ", 125, "Error: unable to start container: crun failed");

        execute(
                context,
                "task",
                "start",
                "-p",
                project,
                "--agent",
                "preview",
                "--no-gate",
                "--conversation",
                "plan-7");

        assertThat(out.toString()).as("kept: %s", err).contains("kept      porelo-uc_shell");
        assertThat(
                        org.fuin.porelo.wire.TaskProfile.readFrom(
                                context.paths().tasks().taskRecord("porelo-uc_shell")))
                .as("saved beside the task")
                .extracting(org.fuin.porelo.wire.TaskProfile::conversation)
                .isEqualTo("plan-7");
    }

    @ParameterizedTest(name = "reads its project {0}, its run ends {1}")
    @org.junit.jupiter.params.provider.CsvSource({"false, 0", "true, 3", "true, 0"})
    void aTaskPastItsHandOverCarriesTheCallersKeyAfterAReboot(
            boolean reading, int exit, @TempDir Path dir) throws IOException {

        // Past the hand-over, its cleanUp saves nothing: a run that ends leaves its task up, and a
        // task that read is stopped and kept, whose stop saves again. The task left up has only the
        // save before the hand-over to carry its caller's key past a reboot.
        final PoreloContext context = modelContext(dir, false);
        final String project = projectFile(dir, MINIMAL);
        ownMain(context, dir);
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\nexit " + exit + "\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        final List<String> arguments = new ArrayList<>(List.of("task", "start"));
        if (reading) {
            arguments.add("--all-repositories");
        }
        arguments.addAll(
                List.of(
                        "--agent",
                        "preview",
                        "--prompt",
                        "work",
                        "--caller-key",
                        "offer-17",
                        "-p",
                        project));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final int code;
        try {
            code = execute(context, arguments.toArray(String[]::new));
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }

        assertThat(code).as("the run's own verdict: %s", err).isEqualTo(exit == 0 ? 0 : 70);
        if (reading) {
            assertThat(out.toString()).as("kept: %s", out).contains("kept      ");
        } else {
            assertThat(out.toString())
                    .as("handed over, and left up after its run: %s", out)
                    .doesNotContain("kept      ");
        }
        final String container;
        try (java.util.stream.Stream<Path> records =
                Files.list(context.paths().tasks().taskRecord("x").getParent())) {
            container =
                    records.map(path -> path.getFileName().toString())
                            .filter(name -> name.startsWith("porelo-"))
                            .findFirst()
                            .orElseThrow();
        }
        // The reboot empties the runtime directory.
        final Path runtime = context.paths().tasks().containerState(container);
        if (Files.exists(runtime)) {
            try (java.util.stream.Stream<Path> paths = Files.walk(runtime)) {
                for (final Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
        runner.answering(
                "ps",
                container + "\tExited (0) 1 minute ago\t1788500000\t0\tuc\tguarded\tuc\t\t\n");
        final TaskInventory inventory = new TaskInventory(TaskInventory.Parts.of(context), null);
        assertThat(inventory.rows(inventory.tasks()))
                .singleElement()
                .satisfies(row -> assertThat(row).containsEntry("callerKey", "offer-17"));
    }

    @ParameterizedTest(name = "reads its project {0}")
    @ValueSource(booleans = {false, true})
    void aStartNamingNoPartsOrPlaceWorksOnItsOwnAtItsOwnGatePushAndOneWithoutAGateHasNoPlace(
            boolean reading, @TempDir Path dir) throws IOException {

        // As the window starts a task today: no parts and no place, and List shows the parts and
        // place it recorded after it.
        final PoreloContext context = modelContext(dir, false);
        final String project = projectFile(dir, MINIMAL);
        ownMain(context, dir);
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\nexit 0\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        final List<String> arguments = new ArrayList<>(List.of("task", "start"));
        if (reading) {
            arguments.add("--all-repositories");
        }
        arguments.addAll(List.of("--agent", "preview", "--prompt", "work", "-p", project));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final int code;
        try {
            code = execute(context, arguments.toArray(String[]::new));
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }

        assertThat(code).as("started: %s", err).isZero();
        final String container;
        try (java.util.stream.Stream<Path> records =
                Files.list(context.paths().tasks().taskRecord("x").getParent())) {
            container =
                    records.map(path -> path.getFileName().toString())
                            .filter(name -> name.startsWith("porelo-"))
                            .findFirst()
                            .orElseThrow();
        }
        runner.answering("ps", container + "\tUp 4 minutes\t1788500000\t0\tuc\tguarded\tuc\t\t\n");
        final TaskInventory inventory = new TaskInventory(TaskInventory.Parts.of(context), null);
        final java.util.Map<String, Object> row = inventory.rows(inventory.tasks()).getFirst();
        final java.util.Map<String, Object> record =
                new TaskRunRecords(context).since("uc", java.time.Instant.EPOCH).getFirst();
        assertThat(row).as("nothing held, with a gate or without").containsEntry("held", 0);
        if (reading) {
            assertThat(row)
                    .as("no gate: every repository read, no right and no place")
                    .containsEntry("workspace", "allRepositories")
                    .containsEntry("rights", List.of())
                    .doesNotContainKey("place");
            assertThat(record)
                    .as("nor in its record")
                    .containsEntry("workspace", "allRepositories")
                    .containsEntry("rights", List.of())
                    .doesNotContainKey("place");
        } else {
            final Object own =
                    java.util.Map.of(
                            "gatePush", java.util.Map.of("name", String.valueOf(row.get("named"))));
            assertThat(row).as("its own work").containsEntry("workspace", "own");
            assertThat(List.<Object>copyOf((List<?>) row.get("rights")))
                    .as("with the default rights")
                    .containsExactlyInAnyOrder("push", "reply");
            assertThat(row).as("at its own gate push").containsEntry("place", own);
            assertThat(record)
                    .as("and its record says the same")
                    .containsEntry("workspace", "own")
                    .containsEntry("place", own)
                    .containsEntry("held", 0L);
            assertThat(List.<Object>copyOf((List<?>) record.get("rights")))
                    .as("with the default rights in its record")
                    .containsExactlyInAnyOrder("push", "reply");
        }
    }

    @ParameterizedTest(name = "{0} characters")
    @ValueSource(ints = {201, 3})
    void aCallerKeyTooLongOrWithAControlCharacterIsRefusedBeforeAnythingIsMade(
            int length, @TempDir Path dir) throws IOException {

        // 3 stands for a short key with a line break in it, which no listing can show as one line.
        final PoreloContext context = countingContext(dir);
        final String key = length == 3 ? "a\nb" : "k".repeat(length);

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--caller-key",
                        key);

        assertThat(started).as("refused: %s", err).isEqualTo(64);
        assertThat(err.toString()).contains("--caller-key");
        assertThat(runner.lines())
                .as("nothing was made")
                .noneMatch(line -> line.contains("podman create"));
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "with --rm: {0}")
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void aStartThatFailsBeforeItsContainerLeavesItsConversationAndRecords(
            boolean removed, @TempDir Path dir) throws IOException {

        // Failed before podman made the container, kept or not, the start removed a container
        // that never was: its account at the transport, the secret that retires it, its mailbox
        // and its state stayed, with no recorded task a removal could reach them by.
        final char[] passphrase = "test-passphrase".toCharArray();
        final PoreloContext context = countingContext(dir).asking(shown -> passphrase.clone());
        Files.createDirectories(context.vault().path().getParent());
        ProviderRecords.write(context, java.util.Map.of(), passphrase.clone());
        context.openerAsking(false, new PrintWriter(new StringWriter()));
        final Path adapters =
                TransportDirectory.of(context.paths().messaging()).locations().getFirst();
        Files.createDirectories(adapters);
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"retire\"]}");
        runner.answering(
                " setup ", "{\"conversation\":\"!room\",\"reaches\":[\"127.0.0.1:18008\"]}");
        runner.answering(" enroll ", "{\"secrets\":{\"TASK\":\"t-1\"}}");
        runner.answering(" retire ", "{}");
        runner.failing("podman build", 125, "the image does not build");
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "-p",
                                projectFile(
                                        dir,
                                        MINIMAL
                                                + "mail:\n  transports:\n    room: {}\n"
                                                + "  peers:\n    reviewer: { address: 'room:',"
                                                + " trust: vouched }\n"),
                                "--agent",
                                "preview",
                                "--no-gate",
                                "--conversation",
                                "plan-1"));
        if (removed) {
            arguments.add("--rm");
        }

        final int started = execute(context, arguments.toArray(String[]::new));

        assertThat(started).as("it failed: %s", err).isNotZero();
        assertThat(runner.lines())
                .as("it joined the project's conversation first: %s", runner.lines())
                .anyMatch(line -> line.contains(" enroll "));
        assertThat(runner.lines())
                .as("and leaves it: %s", err)
                .anyMatch(line -> line.contains(" retire "));
        assertThat(
                        new TransportLifecycle(
                                        context, TransportDirectory.of(context.paths().messaging()))
                                .secrets("room", "task/porelo-uc-shell"))
                .as("nothing is kept to retire it by")
                .isEmpty();
        assertThat(context.paths().messaging().mailbox("porelo-uc-shell"))
                .as("its mailbox goes")
                .doesNotExist();
        assertThat(context.paths().tasks().containerState("porelo-uc-shell"))
                .as("and its state")
                .doesNotExist();
    }

    @Test
    void aStartIntoAClosedConversationIsRefusedAndLeavesNothingOfTheTask(@TempDir Path dir)
            throws IOException {

        // Harm: the refused start kept its claim on the name, so the task's removal and the
        // project's had an unfinished start to finish that never made anything.
        final char[] passphrase = "test-passphrase".toCharArray();
        final PoreloContext context = countingContext(dir).asking(shown -> passphrase.clone());
        Files.createDirectories(context.vault().path().getParent());
        ProviderRecords.write(context, java.util.Map.of(), passphrase.clone());
        context.openerAsking(false, new PrintWriter(new StringWriter()));
        final Path adapters =
                TransportDirectory.of(context.paths().messaging()).locations().getFirst();
        Files.createDirectories(adapters);
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"conversations\":true,"
                        + "\"lifecycle\":[\"setup\",\"enroll\",\"retire\",\"close\"]}");
        final Path closed = context.paths().xdg().state().resolve("transport/room/retired/uc.json");
        Files.createDirectories(closed.getParent());
        Files.writeString(closed, "[\"plan-1\"]");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(
                                dir,
                                MINIMAL
                                        + "mail:\n  transports:\n    room: {}\n"
                                        + "  peers:\n    reviewer: { address: 'room:',"
                                        + " trust: vouched }\n"),
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--conversation",
                        "plan-1");

        assertThat(started).as("refused: %s", err).isNotZero();
        assertThat(err.toString()).as("said why").contains("plan-1", "has ended");
        assertThat(runner.lines())
                .as("no transport verb and no container: %s", runner.lines())
                .noneMatch(line -> line.contains(" setup ") || line.contains(" enroll "))
                .noneMatch(line -> line.contains("podman create"));
        assertThat(new TaskReservations(context).protectedNames())
                .as("the name is free again")
                .isEmpty();
        assertThat(new TaskReservations(context).projectBusy("uc"))
                .as("no unfinished start holds the project")
                .isNull();
        assertThat(context.paths().tasks().containerState("porelo-uc_shell"))
                .as("no state of it")
                .doesNotExist();
        assertThat(
                        new TransportLifecycle(
                                        context, TransportDirectory.of(context.paths().messaging()))
                                .secrets("room", "task/porelo-uc_shell"))
                .as("and nothing of it in the vault")
                .isEmpty();
    }

    @Test
    void aStartThatFailsBeforeItsContainerLeavesAContainerOfItsNameItDidNotMake(@TempDir Path dir)
            throws IOException {

        // Existing state without a proven owner prevents reservation. This attempt cannot stop
        // the container or helper that another attempt may own.
        final PoreloContext context = countingContext(dir);
        runner.failing("podman build", 125, "the image does not build");
        runner.answering("{{.Id}}", "0123456789ab");
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        final Process helper = new ProcessBuilder("sleep", "60").start();
        try {
            org.fuin.porelo.wire.HelperPid.record(state.resolve("vault.pid"), helper.toHandle());

            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(started).as("it failed: %s", err).isNotZero();
            assertThat(runner.lines())
                    .as("the container it did not make is left alone: %s", runner.lines())
                    .noneMatch(line -> line.contains("podman stop"))
                    .noneMatch(line -> line.contains("podman rm"));
            assertThat(helper.waitFor(100, java.util.concurrent.TimeUnit.MILLISECONDS))
                    .as("a refusal before reservation cannot stop an unowned helper: %s", err)
                    .isFalse();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        } finally {
            helper.destroyForcibly();
        }
    }

    @Test
    void aKeptTaskWhoseStartFailsAfterItsContainerIsUpIsStopped(@TempDir Path dir)
            throws IOException {

        // Any start that fails once its container is up, not only one whose setup failed: kept, it
        // was left running with its helpers while the start answered that it had failed.
        final PoreloContext context = countingContext(dir);
        runner.timingOut("{{.State.Pid}}");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("failed: %s", err).isEqualTo(70);
        assertThat(runner.lines())
                .as("the container it started is stopped: %s", runner.lines())
                .anyMatch(line -> line.contains("podman stop"));
    }

    @Test
    void aGatedTaskWhoseAgentSetupFailsStartsNothingAfterItsContainer(@TempDir Path dir)
            throws IOException {

        // Set up after its gate, a host's forge token had been taken for it, right before the gate,
        // and nothing recorded that a removal would retire it by. The host's helper is at a fixed
        // root-owned path no unit test has, so the gate stands for what follows the container.
        final PoreloContext context = countingContext(dir);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/preview.yaml.setup-fails"), "");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview");

        assertThat(started).as("refused: %s", err).isEqualTo(70);
        assertThat(out.toString())
                .as("its gate is never started: %s", out)
                .contains("started   yes")
                .doesNotContain("gate      http");
        assertThat(err.toString())
                .as("nor its workspace prepared: %s", err)
                .contains("could not prepare the agent's files")
                .doesNotContain("workspace");
    }

    @Test
    void anAgentsFileInTheWorkspaceIsPlacedOnlyOnceTheWorkspaceIsCheckedOut(@TempDir Path dir)
            throws IOException {

        // Placed first, a file the repository also tracks stopped the workspace's checkout, which
        // refuses to overwrite it, and the workspace was left without the push that reaches the
        // gate. What goes elsewhere is still placed before the gate.
        final PoreloContext context = countingContext(dir);
        Files.writeString(context.paths().xdg().data().resolve("adapters/preview.yaml.places"), "");
        // What goes into the container, the files and the checkout alike, in the order it went.
        final Path said = dir.resolve("podman.said");
        final Path podman = dir.resolve("logging-podman");
        Files.writeString(
                podman,
                "#!/bin/sh\nprintf '%s\\n' \"$*\" >> " + shellArgument(said.toString()) + "\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        // Its helpers are no part of it: run as this build's porelo, its gate served whatever
        // project of that name the account itself has, and outlived the test.
        final Path helpers = helperStandIns(dir);
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        final int started;
        try {
            started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview");
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers.getParent());
        }

        assertThat(started).as("started: %s", err).isZero();
        assertThat(
                        ProcessHandle.allProcesses()
                                .map(process -> process.info().commandLine().orElse(""))
                                .filter(line -> line.contains(dir.toString()))
                                .filter(line -> line.contains(" gate serve ")))
                .as("no gate of this build is left serving the account's own projects")
                .isEmpty();
        final List<String> lines = Files.readAllLines(said);
        final int checkout = indexOf(lines, "git init -q");
        assertThat(checkout).as("the workspace is checked out: %s", lines).isNotNegative();
        assertThat(indexOf(lines, "tee " + TaskWorkspace.MOUNT + "/.preview/settings.json"))
                .as("the file in the workspace is placed after its checkout: %s", lines)
                .isGreaterThan(checkout);
        assertThat(indexOf(lines, "tee /home/agent/.preview.json"))
                .as("the agent's own file before it: %s", lines)
                .isNotNegative()
                .isLessThan(checkout);
    }

    @Test
    void aRunAtAPullRequestStartsOnceTheMailboxExistsAndBeforeTheAgent(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = countingContext(dir);
        final List<String> order = new ArrayList<>();
        final List<String> seen = new ArrayList<>();

        final int code =
                launchAtPullRequest(
                        context,
                        dir,
                        (container, place) -> {
                            order.add("run");
                            seen.add(container + " " + place.pullRequest());
                            assertThat(context.paths().messaging().mailbox(container))
                                    .as("its mailbox exists when its run starts")
                                    .isDirectory();
                            assertThat(
                                            RunPlace.readFrom(
                                                    context.paths()
                                                            .tasks()
                                                            .containerState(container)))
                                    .as("its place is recorded when its run starts")
                                    .isEqualTo(place);
                        },
                        order);

        assertThat(code).as("started: %s", err).isZero();
        assertThat(seen)
                .as("the run started for the task at its pull request")
                .containsExactly("porelo-uc_shell https://review.stub.invalid/uc/uc/pull/7");
        assertThat(order).as("the run before the agent").containsExactly("run", "agent");
    }

    @Test
    void aRunThatRefusesToStartRemovesTheTaskAndReachesTheCallerAsItWas(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = countingContext(dir);
        final List<String> order = new ArrayList<>();
        final IllegalStateException refusal = new IllegalStateException("the forge said no");

        final Throwable thrown =
                org.assertj.core.api.Assertions.catchThrowable(
                        () ->
                                launchAtPullRequest(
                                        context,
                                        dir,
                                        (container, place) -> {
                                            throw refusal;
                                        },
                                        order));

        assertThat(thrown).as("the refusal as the run gave it").isSameAs(refusal);
        assertThat(order).as("no agent ran").isEmpty();
        assertThat(runner.lines())
                .as("the container it made is removed: %s", runner.lines())
                .anyMatch(line -> line.contains("podman rm") || line.contains("podman stop"));
    }

    @Test
    void anAgentRefusalOnceTheTaskIsUpIsSaidInItsOwnWordsAndEndsTheStartWith69(@TempDir Path dir)
            throws IOException {
        // "Several agents are installed" is a sentence for a person: printed as an object it
        // reached an interface as a Java class name, with the exit code of a defect.
        final PoreloContext context = countingContext(dir);

        final int code =
                launchHandingOver(
                        context,
                        dir,
                        MINIMAL,
                        null,
                        true,
                        org.fuin.porelo.wire.TaskMode.SHELL,
                        running -> {
                            throw new org.fuin.porelo.agent.api.AgentException(
                                    "marker agent refusal");
                        });

        assertThat(code).as("an agent's refusal: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .as("said in its own words, every line in order")
                .isEqualTo(
                        "porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked\n"
                                + "porelo: marker agent refusal\n");
        assertThat(out.toString().replace(dir.toString(), "<dir>"))
                .as("what the output said, every line in order")
                .isEqualTo(
                        SHELL_STARTED
                                + """
                                kept      porelo-uc_shell - it failed, so nothing was removed
                                          look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                          - which offers to start it again -
                                          discard with 'porelo task remove porelo-uc_shell'
                                """);
        assertThat(err.toString()).as("never as a class name").doesNotContain("AgentException");
        assertThat(runner.lines())
                .as("the container it made is removed: %s", runner.lines())
                .anyMatch(line -> line.contains("podman rm") || line.contains("podman stop"));
    }

    @Test
    void anyOtherFailureOnceTheTaskIsUpEndsTheStartWith70AndRemovesWhatItMade(@TempDir Path dir)
            throws IOException {
        // A failure nothing names still ends the start as a failed one: thrown on, it left the
        // container and its helpers running while the caller learned of no exit code at all.
        final PoreloContext context = countingContext(dir);

        final int code =
                launchHandingOver(
                        context,
                        dir,
                        MINIMAL,
                        null,
                        true,
                        org.fuin.porelo.wire.TaskMode.SHELL,
                        running -> {
                            throw new IllegalStateException("marker failure");
                        });

        assertThat(code).as("a failed start: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .as("what failed is named, every line in order")
                .isEqualTo(
                        "porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked\n"
                                + "porelo: java.lang.IllegalStateException: marker failure\n");
        assertThat(out.toString().replace(dir.toString(), "<dir>"))
                .as("what the output said, every line in order")
                .isEqualTo(
                        SHELL_STARTED
                                + """
                                kept      porelo-uc_shell - it failed, so nothing was removed
                                          look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                          - which offers to start it again -
                                          discard with 'porelo task remove porelo-uc_shell'
                                """);
        assertThat(runner.lines())
                .as("the container it made is removed: %s", runner.lines())
                .anyMatch(line -> line.contains("podman rm") || line.contains("podman stop"));
    }

    @Test
    void aStartThatSucceedsSaysItsLinesOnBothStreamsInOrderAndEndsStartedWithTheHandOversCode(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = countingContext(dir);

        final StartResult result =
                shellStart(
                        context,
                        dir,
                        running -> 0,
                        context::agents,
                        new PrintWriter(out, true),
                        new PrintWriter(err, true));

        assertThat(result).isEqualTo(new StartResult.Started(0));
        assertThat(err.toString().replace(dir.toString(), "<dir>"))
                .as("what the error stream said")
                .isEqualTo(
                        "porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked\n");
        assertThat(out.toString().replace(dir.toString(), "<dir>"))
                .as("what the output said")
                .isEqualTo(SHELL_STARTED);
    }

    @Test
    void agentsThatFailToCloseAfterTheHandOverReturnedEndTheStartWith70AndStopAndKeepWhatItMade(
            @TempDir Path dir) throws IOException {
        // The agents are closed by the same scope that handed the task over: a close that fails
        // is a failure of the start like any other, not an exception thrown past its caller.
        final PoreloContext context = countingContext(dir);
        final java.util.concurrent.atomic.AtomicBoolean handedOver =
                new java.util.concurrent.atomic.AtomicBoolean();

        final String said =
                saidOnOneStream(
                        context,
                        dir,
                        running -> {
                            handedOver.set(true);
                            return 0;
                        },
                        agentsFailingToCloseAfter(
                                context,
                                new AgentDirectory(context.paths().adapterRoots()).locations(),
                                handedOver));

        assertThat(handedOver).as("the hand-over ran: %s", said).isTrue();
        assertThat(said.substring(said.indexOf("porelo: ")))
                .as("the cause, then what the clean-up did, in order")
                .isEqualTo(
                        """
                        porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked
                        porelo: java.lang.IllegalStateException: marker close
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 70
                        """);
        assertThat(runner.lines())
                .as("the container it made is stopped and kept, never removed: %s", runner.lines())
                .filteredOn(line -> line.contains("podman rm") || line.contains("podman stop"))
                .containsExactly("podman stop --time 5 0123456789abcdef");
    }

    @Test
    void aCertificationRefusedOnceTheTaskIsUpEndsTheStartWith65AndSaysItThenItsCleanUp(
            @TempDir Path dir) throws IOException {
        assertThat(
                        saidWhenHandOverFailsWith(
                                dir, new TaskCertification.Refused("marker certification")))
                .isEqualTo(
                        """
                        porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked
                        porelo: marker certification
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 65
                        """);
    }

    @Test
    void aHoldOnceTheTaskIsUpEndsTheStartWith75AndSaysItThenItsCleanUp(@TempDir Path dir)
            throws IOException {
        assertThat(saidWhenHandOverFailsWith(dir, new StartsHolds.Refused("marker hold")))
                .isEqualTo(
                        """
                        porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked
                        porelo: marker hold
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 75
                        """);
    }

    @Test
    void aBrokerThatIsDownOnceTheTaskIsUpEndsTheStartWith70AndSaysItThenItsCleanUp(
            @TempDir Path dir) throws IOException {
        assertThat(saidWhenHandOverFailsWith(dir, new CredentialWiring.BrokerDown("marker broker")))
                .isEqualTo(
                        """
                        porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 70
                        """);
    }

    @Test
    void anEndpointThisMachineLacksOnceTheTaskIsUpEndsTheStartWith69AndSaysItThenItsCleanUp(
            @TempDir Path dir) throws IOException {
        assertThat(
                        saidWhenHandOverFailsWith(
                                dir,
                                new McpWiring.Refused(
                                        McpWiring.Refusal.NOT_INSTALLED, "marker endpoint")))
                .isEqualTo(
                        """
                        porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked
                        porelo: marker endpoint
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 69
                        """);
    }

    @Test
    void anEndpointThatFailsOnceTheTaskIsUpEndsTheStartWith70AndSaysItThenItsCleanUp(
            @TempDir Path dir) throws IOException {
        assertThat(
                        saidWhenHandOverFailsWith(
                                dir,
                                new McpWiring.Refused(McpWiring.Refusal.FAILED, "marker endpoint")))
                .isEqualTo(
                        """
                        porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked
                        porelo: marker endpoint
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 70
                        """);
    }

    @Test
    void aSessionEndThatCannotBeKeptOnceTheTaskIsUpEndsTheStartWith70AndSaysItThenItsCleanUp(
            @TempDir Path dir) throws IOException {
        assertThat(saidWhenHandOverFailsWith(dir, new TaskRecords.ProfileNotKept("marker profile")))
                .isEqualTo(
                        """
                        porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked
                        porelo: marker profile
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 70
                        """);
    }

    @Test
    void aStartThatFailsOnceHandedOverSaysItsCauseAndThenItsCleanUp(@TempDir Path dir)
            throws IOException {
        // One stream for both, as a terminal shows them: the cause first, then what the clean-up
        // did with the task, each line as it is said.
        final PoreloContext context = countingContext(dir);
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");

        final String said =
                saidOnOneStream(
                        context,
                        dir,
                        running -> {
                            throw new org.fuin.porelo.agent.api.AgentException(
                                    "marker agent refusal");
                        });

        assertThat(said.substring(said.indexOf("porelo: marker agent refusal")))
                .isEqualTo(
                        """
                        porelo: marker agent refusal
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 69
                        """);
    }

    @Test
    void aStartWhoseContainerDoesNotStartSaysItsCauseAndThenItsCleanUp(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = countingContext(dir);
        runner.answering("{{.State.Pid}}", "0 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        runner.failing("start", 125, "hook failed");

        final String said =
                saidOnOneStream(
                        context,
                        dir,
                        running -> {
                            throw new AssertionError("a container that did not start is no task");
                        });

        assertThat(said.substring(said.indexOf("porelo: ")))
                .isEqualTo(
                        """
                        porelo: 'podman start porelo-uc_shell' failed with exit code 125: hook failed
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 70
                        """);
    }

    @Test
    void aTaskAuthorityThatIsNoRegularFileRefusesTheStartInItsOwnWords(@TempDir Path dir)
            throws IOException {
        // The host authority a task is handed is read before its container exists; one that is
        // no regular file of this account's is refused with how to fix it, never as a class name.
        final PoreloContext context = countingContext(dir);
        final Path authority = context.paths().taskCaCertificates();
        Files.createDirectories(authority);

        final int code =
                launchHandingOver(
                        context,
                        dir,
                        MINIMAL,
                        null,
                        true,
                        org.fuin.porelo.wire.TaskMode.SHELL,
                        running -> 0);

        assertThat(saidBy(dir, code))
                .isEqualTo(
                        """
                exit 70
                err:
                porelo: <dir>/config/porelo/task-ca-certificates.pem must be a regular file owned by this account; replace it with the host authority's PEM certificates and run chmod 600 <dir>/config/porelo/task-ca-certificates.pem
                out:
                agent preview, named with --agent
                task           shell
                project        uc
                repository     uc (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (uc))
                task image     porelo/uc
                subagents      none
                agent     preview\s
                reachable      agent.example.com          agent preview
                               raw.githubusercontent.com  refused on purpose by agent preview
                               ports 80 and 443; everything else is NXDOMAIN
                """);
        assertThat(err.toString()).as("never as a class name").doesNotContain("Refused");
        assertThat(runner.lines())
                .as("no container is made for it: %s", runner.lines())
                .noneMatch(line -> line.contains("podman create"));
    }

    @Test
    void anAgentTaskWhoseGateDidNotOpenIsRefusedBeforeAnythingIsBuilt(@TempDir Path dir)
            throws IOException {
        // An agent's work leaves through the gate: started without one, it worked on an empty
        // workspace with nowhere to hand its work back, and the start said exit 0.
        final PoreloContext context = countingContext(dir);

        final StartResult ended =
                launchEnded(
                        context,
                        dir,
                        OFFLINE,
                        nowhere(dir),
                        false,
                        org.fuin.porelo.wire.TaskMode.AGENT,
                        running -> 0);

        assertThat(reasonOf(ended)).isEqualTo(StartRefusal.GATE_NOT_OPEN);
        assertThat(saidBy(dir, ended.exitCode()))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: 'uc' is offline, so it takes no --upstream: nothing connects out for it, not even the host. Bring the repository in as a file with 'porelo gate restore', or start from a checkout of it on this machine.
                porelo: nothing was created; the agent would work in an empty workspace with nowhere to hand its work back. Fix what is said above, or '--attach shell' starts a shell without a gate
                out:
                agent preview, named with --agent
                task           shell
                project        uc
                repository     uc (the project's own)
                security class offline
                base image     ubuntu:24.04  (from the project's image (uc))
                task image     porelo/uc
                subagents      none
                branch         porelo/shell
                """);
        assertGateRefusedThenStartStopped(
                "porelo: nothing was created; the agent would work in an empty workspace with"
                        + " nowhere to hand its work back. Fix what is said above, or '--attach"
                        + " shell' starts a shell without a gate");
        assertThat(runner.lines())
                .as("nothing is built or made for it: %s", runner.lines())
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @Test
    void aTaskWithHostServicesWhoseGateDidNotOpenIsRefusedInEveryMode(@TempDir Path dir)
            throws IOException {
        // A host service is answered with the gate's address: a task whose gate did not open has
        // none, a shell as much as an agent, and it failed late, at the image.
        final PoreloContext context = countingContext(dir);

        final StartResult ended =
                launchEnded(
                        context,
                        dir,
                        OFFLINE
                                + """
                                egress:
                                  host_services: ["forge.internal.example"]
                                """,
                        nowhere(dir),
                        false,
                        org.fuin.porelo.wire.TaskMode.SHELL,
                        running -> 0);

        assertThat(reasonOf(ended)).isEqualTo(StartRefusal.GATE_NOT_OPEN);
        assertThat(saidBy(dir, ended.exitCode()))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: 'uc' is offline, so it takes no --upstream: nothing connects out for it, not even the host. Bring the repository in as a file with 'porelo gate restore', or start from a checkout of it on this machine.
                porelo: nothing was created; the project's host services (forge.internal.example) are reached at the gate's address, and this task would have no gate, since it did not open: fix what is said above
                out:
                agent preview, named with --agent
                task           shell
                project        uc
                repository     uc (the project's own)
                security class offline
                base image     ubuntu:24.04  (from the project's image (uc))
                task image     porelo/uc
                subagents      none
                branch         porelo/shell
                """);
        assertGateRefusedThenStartStopped(
                "porelo: nothing was created; the project's host services (forge.internal.example)"
                        + " are reached at the gate's address, and this task would have no gate,"
                        + " since it did not open: fix what is said above");
        assertThat(runner.lines())
                .as("nothing is built or made for it: %s", runner.lines())
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @Test
    void aNewReviewerAtAPullRequestStandsAtItsPinnedHeadBeforeItsAgentRuns(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = countingContext(dir);
        final Path podman = loggingPodman(dir, false);
        final List<String> order = new ArrayList<>();
        final List<String> atBegin = new ArrayList<>();
        final List<String> atAgent = new ArrayList<>();

        final int code =
                withPodman(
                        podman,
                        () ->
                                launchAtPullRequest(
                                        context,
                                        dir,
                                        org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                                java.util.List.of(
                                                        org.fuin.porelo.gate.review.Right.REPLY,
                                                        org.fuin.porelo.gate.review.Right
                                                                .OPEN_THREADS)),
                                        (container, place) -> {
                                            order.add("run");
                                            atBegin.addAll(said(dir));
                                        },
                                        order,
                                        () -> atAgent.addAll(said(dir))));

        assertThat(code).as("started: %s", err).isZero();
        assertThat(order).as("the run before the agent").containsExactly("run", "agent");
        assertThat(atBegin)
                .as("its workspace is made before its run is pinned: %s", atBegin)
                .noneMatch(line -> line.contains(TO_PINNED));
        assertThat(atAgent)
                .as("its workspace fetched and stood at its pinned head before its agent ran")
                .filteredOn(line -> line.contains(TO_PINNED))
                .singleElement()
                .matches(TaskRunCommandTest::fetchesThenStandsAtPinned, "fetches, then checks out");
    }

    @Test
    void aReaderAtAnotherTasksPullRequestRecordsNoAccount(@TempDir Path dir) throws Exception {
        // Built as the start builds it, from what was named.
        final TaskParts parts =
                new TaskParts.Asked(
                                java.util.Set.of(org.fuin.porelo.gate.review.Right.REPLY),
                                null,
                                null,
                                false,
                                false,
                                false,
                                false)
                        .atAnothersWork();
        final PoreloContext context = countingContext(dir);
        final List<RunPlace> seen = new ArrayList<>();

        final int code =
                withPodman(
                        loggingPodman(dir, false),
                        () ->
                                launchAtPullRequest(
                                        context,
                                        dir,
                                        parts,
                                        (container, place) ->
                                                seen.add(
                                                        RunPlace.readFrom(
                                                                context.paths()
                                                                        .tasks()
                                                                        .containerState(
                                                                                container))),
                                        new ArrayList<>(),
                                        () -> {}));

        assertThat(code).as("started: %s", err).isZero();
        assertThat(seen).as("its place, recorded when its run starts").hasSize(1);
        final RunPlace recorded = seen.getFirst();
        assertThat(recorded).as("its place, recorded").isNotNull();
        assertThat(recorded.parts().readsAnothersWork()).as("another task's work").isTrue();
        assertThat(recorded.parts().document())
                .as("no account is recorded")
                .doesNotContainKey("writeAs");
    }

    @Test
    void aNewReviewerWhoseWorkspaceCannotStandAtItsPinnedHeadIsRefusedBeforeItsAgentRuns(
            @TempDir Path dir) throws Exception {
        final PoreloContext context = countingContext(dir);
        final Path podman = loggingPodman(dir, true);
        final List<String> order = new ArrayList<>();

        final Throwable thrown =
                org.assertj.core.api.Assertions.catchThrowable(
                        () ->
                                withPodman(
                                        podman,
                                        () ->
                                                launchAtPullRequest(
                                                        context,
                                                        dir,
                                                        org.fuin.porelo.gate.review.TaskParts
                                                                .anothersWork(
                                                                        java.util.List.of(
                                                                                org.fuin.porelo.gate
                                                                                        .review
                                                                                        .Right
                                                                                        .REPLY,
                                                                                org.fuin.porelo.gate
                                                                                        .review
                                                                                        .Right
                                                                                        .OPEN_THREADS)),
                                                        (container, place) -> order.add("run"),
                                                        order,
                                                        () -> {})));

        assertThat(thrown)
                .as("refused as a run that cannot begin, which the start answers with 69")
                .isInstanceOf(TaskLaunch.RunStarts.Refused.class)
                .hasMessageContaining("workspace " + TaskWorkspace.MOUNT);
        assertThat(order).as("its run began, its agent never ran").containsExactly("run");
        assertThat(runner.lines())
                .as("the container it made is stopped: %s", runner.lines())
                .anyMatch(line -> line.contains("podman rm") || line.contains("podman stop"));
    }

    @Test
    void anAuthorAtItsOwnPullRequestIsNotMovedToAPinnedHead(@TempDir Path dir) throws Exception {
        final PoreloContext context = countingContext(dir);
        final Path podman = loggingPodman(dir, false);
        final List<String> order = new ArrayList<>();

        final int code =
                withPodman(
                        podman,
                        () ->
                                launchAtPullRequest(
                                        context,
                                        dir,
                                        TaskParts.ownWork(),
                                        (container, place) -> order.add("run"),
                                        order,
                                        () -> {}));

        assertThat(code).as("started: %s", err).isZero();
        assertThat(order).as("its run began and its agent ran").containsExactly("run", "agent");
        assertThat(said(dir))
                .as("its workspace stays as its start made it")
                .noneMatch(line -> line.contains(TO_PINNED));
    }

    @Test
    void theGateOfATaskWhoseRightsHoldNoPushIsToldToRefusePushes(@TempDir Path dir)
            throws Exception {
        final TaskParts withoutPush =
                new TaskParts(
                        TaskParts.Workspace.OWN,
                        List.of(),
                        true,
                        java.util.Set.of(org.fuin.porelo.gate.review.Right.REPLY),
                        false);

        assertThat(gateStartedFor(dir, withoutPush))
                .as("the gate's recorded command line")
                .contains(GateWiring.NO_PUSH);
    }

    @Test
    void theGateOfATaskThatMayPushTakesItsPushes(@TempDir Path dir) throws Exception {
        assertThat(gateStartedFor(dir, TaskParts.ownWork()))
                .as("the gate's recorded command line")
                .doesNotContain(GateWiring.NO_PUSH);
    }

    @Test
    void thePinnedGateOfATaskThatReadsAnothersWorkIsNeverToldOfPushes(@TempDir Path dir)
            throws Exception {
        // Its gate takes no push of any kind already; the option is for a gate that otherwise
        // would.
        assertThat(
                        gateStartedFor(
                                dir,
                                TaskParts.anothersWork(
                                        List.of(org.fuin.porelo.gate.review.Right.REPLY))))
                .as("the pinned gate's recorded command line")
                .contains("--pinned-repository")
                .doesNotContain(GateWiring.NO_PUSH);
    }

    @Test
    void aReviewerBroughtBackWithoutAPlaceStandsAtItsPinnedHeadBeforeItsAgentRuns(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir, true);
        final List<String> order = new ArrayList<>();

        final @org.jspecify.annotations.Nullable LaunchExisting resumed =
                reviewerResumed(context, dir, loggingPodman(dir, false), order);

        assertThat(order).as("its run began").containsExactly("run");
        assertThat(resumed)
                .as("brought back, for its agent to run: %s", err)
                .isNotNull()
                .extracting(LaunchExisting::code)
                .isEqualTo(0);
        assertThat(said(dir))
                .as("its workspace fetched and stood at its pinned head")
                .filteredOn(line -> line.contains(TO_PINNED))
                .singleElement()
                .matches(TaskRunCommandTest::fetchesThenStandsAtPinned, "fetches, then checks out");
    }

    @Test
    void aReviewerBroughtBackWhoseWorkspaceCannotStandAtItsPinnedHeadIsRefused(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir, true);
        final List<String> order = new ArrayList<>();

        final @org.jspecify.annotations.Nullable LaunchExisting resumed =
                reviewerResumed(context, dir, loggingPodman(dir, true), order);

        assertThat(resumed)
                .as("refused, so its agent does not run: %s", err)
                .isNotNull()
                .extracting(LaunchExisting::code)
                .isEqualTo(69);
        assertThat(err.toString())
                .as("says its workspace, never a token")
                .contains("workspace " + TaskWorkspace.MOUNT)
                .doesNotContain("GIT_CONFIG");
    }

    @Test
    void aTaskKeptAfterItsStartFailedComesBackWithTheHelpersItHad(@TempDir Path dir)
            throws IOException {

        // Its gate was up when its agent's file in the workspace could not be placed; kept, the
        // start recorded none of it, and a start that brought it back brought no gate.
        final PoreloContext context = countingContext(dir);
        Files.writeString(context.paths().xdg().data().resolve("adapters/preview.yaml.places"), "");
        final Path podman = dir.resolve("refusing-podman");
        Files.writeString(
                podman,
                "#!/bin/sh\ncase \"$*\" in *'tee "
                        + TaskWorkspace.MOUNT
                        + "/'*) exit 1 ;; esac\nexit 0\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final Path helpers = helperStandIns(dir);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        try {
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview");
            assertThat(started).as("refused: %s", err).isEqualTo(70);
            assertThat(out.toString())
                    .as("its gate was up, and it is kept to start again: %s", out)
                    .contains("gate      http")
                    .contains("which offers to start it again");
            // As podman lists it: the id the start recorded and the task's label.
            final String recorded =
                    org.fuin.porelo.wire.Sidecar.recordedId(
                            context.paths().tasks().containerState("porelo-uc_shell"));
            assertThat(recorded).as("the kept start recorded its container's id").isNotNull();
            runner.answering("{{.State.Status}}", "exited");
            runner.answering("{{.Id}}", recorded);
            runner.answering(
                    "ps",
                    RUNNING_SHELL
                            .replace("porelo-uc-shell", "porelo-uc_shell")
                            .replace("Up 4 minutes", "Exited (0) 4 minutes ago")
                            .replace("\t\n", "\t\t" + recorded + "\tshell\n"));

            assertThat(new TaskControl(context).resume("porelo-uc_shell").outcome())
                    .as("it comes back with what it had: %s", err)
                    .isNotEqualTo(TaskControl.Outcome.NO_HELPERS_RECORDED)
                    .isNotEqualTo(TaskControl.Outcome.NO_CONTAINER);
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers.getParent());
        }
    }

    @Test
    void aStartWhoseGateNeverRecordsItsPidFailsAndLeavesNoHelperRunning(@TempDir Path dir)
            throws IOException {

        // Answered 0, such a start left a task with no gate, and the gate it had started was named
        // by no pid file, so nothing that cleans up ever found it.
        final PoreloContext context =
                countingContext(dir)
                        .withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        PlantedLog.store(context);
        PlantedLog.open(context);
        final Path directory = Files.createDirectories(dir.resolve("helpers"));
        final Path helpers = directory.resolve("porelo");
        Files.writeString(
                helpers,
                "#!/bin/sh\n"
                        + org.fuin.porelo.app.testsupport.NetworkServicesStandIn.serves()
                        + OwnPorelo.watcher(HelperStandIn.registry(directory), true)
                        + "if [ \"$1\" = gate ] && [ \"$2\" = serve ]; then\n"
                        + HelperStandIn.lines(HelperStandIn.registry(directory), false)
                        + "fi\n"
                        + HelperStandIn.lines(HelperStandIn.registry(directory), true));
        Files.setPosixFilePermissions(
                helpers, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        try {
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview");

            assertThat(started)
                    .as("a gate that never came up fails the start: %s", err)
                    .isEqualTo(70);
            assertThat(err.toString()).contains("the git gate did not come up");
            PlantedLog.assertSaidWithoutVaultValues(err.toString());
            assertThat(HelperStandIn.started(directory))
                    .as("its gate was started: %s", out)
                    .isPositive();
            assertThat(HelperStandIn.anyRunning(directory))
                    .as("and nothing the start made is left running")
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(directory);
        }
    }

    @Test
    void aStartThatLosesTheNameToAnotherStartStopsNothingOfThatOne(@TempDir Path dir)
            throws IOException {

        // Two starts of one name: the one whose create was refused for the taken name cleaned up by
        // the record on disk, which by then was the other's, and stopped the other's task.
        final PoreloContext context = context(dir, true);
        final String other = "f".repeat(64);
        final java.util.concurrent.atomic.AtomicReference<String> named =
                new java.util.concurrent.atomic.AtomicReference<>();
        ((StoppingCommandRunner) runner)
                .beforeCreate(
                        command -> {
                            final String container =
                                    command.arguments()
                                            .get(command.arguments().indexOf("--name") + 1);
                            named.set(container);
                            try {
                                // What the other start recorded, the moment before this create.
                                org.fuin.porelo.wire.Sidecar.recordId(
                                        context.paths().tasks().containerState(container), other);
                                TaskIdentityFixture.record(
                                        context.paths(), container, "uc", "shell", other);
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                            runner.answering(
                                    "ps",
                                    container
                                            + "\tUp 1 second\t\t\tuc\tguarded\tuc\t\t"
                                            + other
                                            + "\tshell\n");
                        });
        runner.failing(
                " create ",
                125,
                "Error: creating container storage: the container name is already in use");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("the second start fails: %s", err).isNotZero();
        assertThat(named.get()).as("it reached its create: %s", err).isNotNull();
        assertThat(runner.lines())
                .as("nothing is stopped or removed of the other start's task")
                .noneMatch(
                        line ->
                                (line.startsWith("podman stop") || line.startsWith("podman rm"))
                                        && line.contains(other));
        assertThat(context.recordedId(named.get()))
                .as("whose record stays as that start wrote it")
                .isEqualTo(other);
    }

    @Test
    void aFailedStartForgetsTheNamesRecordOfAContainerThatIsGone(@TempDir Path dir)
            throws IOException {

        // A start that made nothing left the name's record of a container podman no longer
        // knows: it touched nothing, as for a live one, and the record named a task that was
        // gone.
        final PoreloContext context = context(dir, true);
        final String gone = "e".repeat(64);
        final java.util.concurrent.atomic.AtomicReference<String> named =
                new java.util.concurrent.atomic.AtomicReference<>();
        ((StoppingCommandRunner) runner)
                .beforeCreate(
                        command -> {
                            final String container =
                                    command.arguments()
                                            .get(command.arguments().indexOf("--name") + 1);
                            named.set(container);
                            try {
                                // A record of a container that is gone, the moment before this
                                // create.
                                org.fuin.porelo.wire.Sidecar.recordId(
                                        context.paths().tasks().containerState(container), gone);
                                TaskIdentityFixture.record(
                                        context.paths(), container, "uc", "shell", gone);
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        });
        runner.failing(
                " create ",
                125,
                "Error: creating container storage: the container name is already in use");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("the start fails: %s", err).isNotZero();
        assertThat(named.get()).as("it reached its create: %s", err).isNotNull();
        assertThat(context.recordedId(named.get()))
                .as("the record of the container that is gone is forgotten: %s", err)
                .isNull();
    }

    @Test
    void aStartWhoseBrokerNeverGivesItsTokenFailsAndLeavesItNotRunning(@TempDir Path dir)
            throws IOException {

        // Taken for "nothing brokered", a broker that never wrote its token let the start go on and
        // answer 0 for an agent with no credential, while the broker it started ran on.
        final PoreloContext context =
                brokeredContext(dir)
                        .withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, broker(helpers, false, ownPorelo).toString());
        try {
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(started)
                    .as("a broker that never came up fails the start: %s", err)
                    .isEqualTo(70);
            assertThat(err.toString())
                    .contains("the credential proxy did not come up: it still ran after 2")
                    .contains("'limits.machines'");
            assertThat(HelperStandIn.started(helpers)).as("its broker was started").isEqualTo(1);
            assertThat(HelperStandIn.anyRunning(helpers))
                    .as("and is not left running: %s", out)
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            // What the start's opening cached, as the account's keyring would have kept it.
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aStartWaitsForABrokerThatIsSlowAndStillRuns(@TempDir Path dir) throws IOException {

        final PoreloContext context =
                brokeredContext(dir)
                        .withLimits(org.fuin.porelo.wire.LimitFactors.parse("services=0.1"));
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        final Path program = broker(helpers, true, ownPorelo);
        Files.writeString(
                program,
                Files.readString(program).replaceFirst("previous=\n", "sleep 5\n  previous=\n"));
        System.setProperty(PoreloBinary.NAMED, program.toString());
        try {
            final long before = System.nanoTime();
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");
            final long seconds = java.time.Duration.ofNanos(System.nanoTime() - before).toSeconds();
            assertThat(err.toString())
                    .as("after %s s, exit %s", seconds, started)
                    .doesNotContain("did not come up");
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aStartSaysThatItsBrokerEndedAndHow(@TempDir Path dir) throws IOException {

        final PoreloContext context = brokeredContext(dir);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        final Path program = broker(helpers, true, ownPorelo);
        Files.writeString(
                program,
                Files.readString(program).replaceFirst("previous=\n", "exit 3\n  previous=\n"));
        System.setProperty(PoreloBinary.NAMED, program.toString());
        try {
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");
            assertThat(started).isEqualTo(70);
            assertThat(err.toString())
                    .contains("the credential proxy did not come up: it ended with exit code 3");
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aStartWhoseBrokerNeverRecordsItsPidFailsAndLeavesItNotRunning(@TempDir Path dir)
            throws IOException {

        // Taken as up once its token was there, a broker that never recorded its pid let the start
        // answer 0, and nothing that cleans up by the pid files ever found it.
        final PoreloContext context =
                brokeredContext(dir)
                        .withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(
                PoreloBinary.NAMED, broker(helpers, true, ownPorelo, false, false).toString());
        try {
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(started)
                    .as("a broker that never recorded its pid fails the start: %s", err)
                    .isEqualTo(70);
            assertThat(err.toString()).contains("the credential proxy did not come up");
            PlantedLog.assertSaidWithoutSecrets(err.toString());
            // Nothing was made, so the clean-up removed the task's folder and the log in it.
            assertThat(context.paths().tasks().containerState("porelo-uc_shell")).doesNotExist();
            assertThat(pathsNamed(dir, err + "\n" + out))
                    .as("every path the start names is there after its clean-up: %s", err)
                    .allMatch(Files::exists);
            assertThat(HelperStandIn.started(helpers)).as("its broker was started").isEqualTo(1);
            assertThat(HelperStandIn.anyRunning(helpers))
                    .as("and is not left running: %s", out)
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            // What the start's opening cached, as the account's keyring would have kept it.
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aStartThatCannotReadTheRecordsFailsBeforeAnythingIsMadeOnlyForAProjectWithRepositories(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = brokeredContext(dir);
        installedAdapter(context, "maven");
        final EcosystemDetector adapters =
                new EcosystemDetector() {
                    @Override
                    public org.fuin.porelo.ecosystem.api.Detection detect(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    plugin,
                            final Path checkout,
                            final Path home) {
                        throw new AssertionError("a start with a project file detects nothing");
                    }

                    @Override
                    public List<org.fuin.porelo.ecosystem.api.File> configure(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    plugin,
                            final List<org.fuin.porelo.ecosystem.api.Repository> repositories,
                            final org.fuin.porelo.ecosystem.api.Extension extension,
                            final org.fuin.porelo.wire.LimitFactors limits) {
                        return List.of();
                    }
                };
        // A records file no YAML reader takes.
        final Path records = context.paths().vault().credentialRegistry();
        Files.createDirectories(records.getParent());
        Files.writeString(records, "credentials: [unclosed\n");
        projectFile(
                dir,
                MINIMAL
                        + """
                        tool_repositories:
                          - ecosystem: maven
                            name: corp
                            url: "https://repo.example.org/maven/"
                            credential: corp-nexus
                        """);

        try {
            final int started =
                    startWithAdapters(
                            context, adapters, "-p", "uc", "--agent", "preview", "--no-gate");

            assertThat(started).as("the records cannot be read: %s", err).isEqualTo(69);
            assertThat(err.toString())
                    .contains("the credentials this machine records cannot be read")
                    .contains("nothing was created");

            err.getBuffer().setLength(0);
            projectFile(dir, MINIMAL);
            startWithAdapters(context, adapters, "-p", "uc", "--agent", "preview", "--no-gate");
            assertThat(err.toString())
                    .as("a project that declares no repository never reads the records")
                    .doesNotContain("the credentials this machine records cannot be read");
        } finally {
            // What the start's opening cached, as the account's keyring would have kept it.
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aStartWhoseRepositoryBrokerNeverRecordsItsPidFailsAndLeavesItNotRunning(@TempDir Path dir)
            throws IOException {

        // Taken as up once it listened, and said and gone on without when it was not, a
        // repository broker that never recorded its pid let the start answer 0, and nothing that
        // cleans up by the pid files ever found it.
        final PoreloContext context =
                brokeredContext(dir)
                        .withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        recordsNexus(context);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(
                PoreloBinary.NAMED, repositoryBroker(helpers, ownPorelo, false).toString());
        installedAdapter(context, "maven");
        final EcosystemDetector adapters =
                new EcosystemDetector() {
                    @Override
                    public org.fuin.porelo.ecosystem.api.Detection detect(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    plugin,
                            final Path checkout,
                            final Path home) {
                        throw new AssertionError("a start with a project file detects nothing");
                    }

                    @Override
                    public List<org.fuin.porelo.ecosystem.api.File> configure(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    plugin,
                            final List<org.fuin.porelo.ecosystem.api.Repository> repositories,
                            final org.fuin.porelo.ecosystem.api.Extension extension,
                            final org.fuin.porelo.wire.LimitFactors limits) {
                        return List.of();
                    }
                };
        try {
            projectFile(
                    dir,
                    MINIMAL
                            + """
                            tool_repositories:
                              - ecosystem: maven
                                name: corp
                                url: "https://repo.example.org/maven/"
                                credential: corp-nexus
                            """);
            final int started =
                    startWithAdapters(
                            context, adapters, "-p", "uc", "--agent", "preview", "--no-gate");

            assertThat(started)
                    .as("a repository broker that never recorded its pid fails the start: %s", err)
                    .isEqualTo(70);
            assertThat(err.toString()).contains("the repository broker did not come up");
            PlantedLog.assertSaidWithoutVaultValues(err.toString());
            assertThat(HelperStandIn.started(helpers))
                    .as("the credential broker and the repository broker were started")
                    .isEqualTo(2);
            assertThat(HelperStandIn.anyRunning(helpers))
                    .as("and neither is left running: %s", out)
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            // What the start's opening cached, as the account's keyring would have kept it.
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void anAdapterThatRefusesTheBrokersAddressLeavesNothingOfTheStart(@TempDir Path dir)
            throws Exception {

        // Only the second question has the real address: refused there, the brokers run, the ports
        // are held and the name is claimed, and what is left would keep the next start out.
        final PoreloContext context = brokeredContext(dir);
        recordsNexus(context);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(
                PoreloBinary.NAMED, repositoryBroker(helpers, ownPorelo, true).toString());
        installedAdapter(context, "maven");
        final List<String> asked = new ArrayList<>();
        try {
            projectFile(dir, READ_WITH_A_CREDENTIAL);
            final int started =
                    startWithAdapters(
                            context,
                            notingAddresses(
                                    asked,
                                    address -> {
                                        if (address.contains(REPOSITORY_TOKEN)) {
                                            throw new IllegalStateException("not " + address);
                                        }
                                        return address;
                                    }),
                            "-p",
                            "uc",
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(started).as("refused: %s", err).isEqualTo(69);
            assertThat(asked).as("asked early, and with the broker's address").hasSize(2);
            assertThat(asked.getFirst()).doesNotContain(REPOSITORY_TOKEN);
            assertThat(err.toString()).contains("'maven'", "failed");
            assertThat(out.toString() + err).doesNotContain(REPOSITORY_TOKEN);
            assertThat(runner.lines())
                    .as("no container is made")
                    .noneMatch(line -> line.contains("podman create"));
            assertThat(HelperStandIn.started(helpers)).as("both brokers came up").isEqualTo(2);
            assertThat(HelperStandIn.anyRunning(helpers)).as("and are ended").isFalse();
            assertThat(context.paths().tasks().containerState(MADE)).as("its state").doesNotExist();
            assertThat(context.paths().messaging().mailbox(MADE)).as("its mailbox").doesNotExist();
            assertThat(new TaskReservations(context).protectedNames())
                    .as("its name is free again")
                    .doesNotContain(MADE);
            letGo(java.net.URI.create(asked.getLast()).getPort());
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            forgetsTheOpenedVault(context);
        }
    }

    @Test
    void aStartGivesTheBuildToolTheBrokersAddressAndSaysItsTokenNowhere(@TempDir Path dir)
            throws Exception {

        // The token lets whoever has it read the repositories for as long as the task runs.
        final PoreloContext context = brokeredContext(dir);
        recordsNexus(context);
        runner.answering("/usr/bin/cat /etc/hosts", "169.254.1.2\thost.containers.internal\n");
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final Path placed = dir.resolve("placed");
        final Path said = dir.resolve("podman.said");
        final Path podman = dir.resolve("placing-podman");
        Files.writeString(
                podman,
                "#!/bin/sh\nprintf '%s\\n' \"$*\" >> "
                        + shellArgument(said.toString())
                        + "\ncase \"$*\" in *' tee /home/agent/.m2/settings.xml') cat > "
                        + shellArgument(placed.toString())
                        + " ;; esac\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        System.setProperty(
                PoreloBinary.NAMED, repositoryBroker(helpers, ownPorelo, true).toString());
        installedAdapter(context, "maven");
        final List<String> asked = new ArrayList<>();
        try {
            projectFile(dir, READ_WITH_A_CREDENTIAL);
            final int started =
                    startWithAdapters(
                            context,
                            notingAddresses(asked, address -> address),
                            "-p",
                            "uc",
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(started).as("started: %s", err).isZero();
            assertThat(asked).hasSize(2);
            assertThat(asked.getFirst()).doesNotContain(REPOSITORY_TOKEN);
            assertThat(asked.getLast())
                    .matches(
                            "http://host\\.containers\\.internal:[1-9][0-9]*/"
                                    + REPOSITORY_TOKEN
                                    + "/corp/");
            assertThat(placed).as("the second answer's file").hasContent(asked.getLast());
            assertThat(out.toString() + err)
                    .as("what the start says")
                    .contains("PORELO_REPOSITORY_CORP_URL")
                    .doesNotContain(REPOSITORY_TOKEN);
            assertThat(org.fuin.porelo.app.base.EventLog.of(context).entries(null).toString())
                    .as("the event log")
                    .doesNotContain(REPOSITORY_TOKEN);
            assertThat(String.join("\n", runner.lines()) + Files.readString(said))
                    .as("no command line")
                    .doesNotContain(REPOSITORY_TOKEN);
            final Path state = context.paths().tasks().containerState(MADE);
            assertThat(context.paths().messaging().mailbox(MADE))
                    .as("the name its mailbox is under")
                    .exists();
            assertThat(new TaskReservations(context).protectedNames())
                    .as("the name it is claimed under")
                    .contains(MADE);
            try (var files = Files.list(state)) {
                for (final Path each :
                        files.filter(Files::isRegularFile)
                                .filter(file -> !file.endsWith("repository.token"))
                                .toList()) {
                    assertThat(Files.readString(each, StandardCharsets.ISO_8859_1))
                            .as("%s", each.getFileName())
                            .doesNotContain(REPOSITORY_TOKEN);
                }
            }
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            forgetsTheOpenedVault(context);
        }
    }

    @Test
    void aStartWhoseWatcherNeverRecordsItsPidFailsAndLeavesNoHelperRunning(@TempDir Path dir)
            throws IOException {

        // Taken as up once it listened, a watcher that never recorded its pid let the start answer
        // 0, and nothing that cleans up by the pid files ever found it.
        final PoreloContext context =
                countingContext(dir)
                        .withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        PlantedLog.store(context);
        PlantedLog.open(context);
        final Path directory = Files.createDirectories(dir.resolve("helpers"));
        final Path helpers = directory.resolve("porelo");
        // Every other helper comes up; the watcher listens and never records its pid.
        Files.writeString(
                helpers,
                "#!/bin/sh\n"
                        + OwnPorelo.watcher(HelperStandIn.registry(directory), false)
                        + HelperStandIn.lines(HelperStandIn.registry(directory), true));
        Files.setPosixFilePermissions(
                helpers, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        try {
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--clearance",
                            "prompt");

            assertThat(started)
                    .as("a watcher that never recorded its pid fails the start: %s", err)
                    .isEqualTo(70);
            assertThat(err.toString()).contains("the clearance watcher did not come up");
            PlantedLog.assertSaidWithoutVaultValues(err.toString());
            assertThat(HelperStandIn.started(directory))
                    .as("its helpers were started: %s", out)
                    .isGreaterThanOrEqualTo(2);
            assertThat(HelperStandIn.anyRunning(directory))
                    .as("and nothing the start made is left running")
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(directory);
        }
    }

    @Test
    void aStartWhoseWatcherNeverListensFailsAndLeavesNoHelperRunning(@TempDir Path dir)
            throws IOException {

        // Only warned about, a watcher that never listened left the start answering 0 with no one
        // to ask about a blocked connection, and the watcher running.
        final PoreloContext context = countingContext(dir);
        final Path directory = Files.createDirectories(dir.resolve("helpers"));
        final Path helpers = directory.resolve("porelo");
        // Every helper comes up, recording its pid; the watcher never makes its socket.
        Files.writeString(
                helpers,
                "#!/bin/sh\n" + HelperStandIn.lines(HelperStandIn.registry(directory), true));
        Files.setPosixFilePermissions(
                helpers, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        try {
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--clearance",
                            "prompt");

            assertThat(started)
                    .as("a watcher that never listened fails the start: %s", err)
                    .isEqualTo(70);
            assertThat(err.toString()).contains("the clearance watcher");
            assertThat(HelperStandIn.started(directory))
                    .as("its helpers were started: %s", out)
                    .isGreaterThanOrEqualTo(2);
            assertThat(HelperStandIn.anyRunning(directory))
                    .as("and nothing the start made is left running")
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(directory);
        }
    }

    @Test
    void aStartThatLosesTheNameEndsTheBrokerItStartedAndNoHelperOfTheOther(@TempDir Path dir)
            throws Exception {

        // Returned at once, the start that lost the name left the broker it had started before its
        // create running; swept by the pid files instead, it would end the winner's helpers, which
        // write theirs in the same directory.
        final PoreloContext context = brokeredContext(dir);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, broker(helpers, true, ownPorelo).toString());
        final String other = "f".repeat(64);
        final Process theirs = new ProcessBuilder("sleep", "60").start();
        ((StoppingCommandRunner) runner)
                .beforeCreate(
                        command -> {
                            final String container =
                                    command.arguments()
                                            .get(command.arguments().indexOf("--name") + 1);
                            try {
                                final Path state =
                                        context.paths().tasks().containerState(container);
                                org.fuin.porelo.wire.Sidecar.recordId(state, other);
                                TaskIdentityFixture.record(
                                        context.paths(), container, "uc", "shell", other);
                                // The other start's gate, recorded where every start of the name
                                // records its helpers.
                                org.fuin.porelo.wire.HelperPid.record(
                                        state.resolve("gate.pid"), theirs.toHandle());
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                            runner.answering(
                                    "ps",
                                    container
                                            + "\tUp 1 second\t\t\tuc\tguarded\tuc\t\t"
                                            + other
                                            + "\tshell\n");
                        });
        runner.failing(
                " create ",
                125,
                "Error: creating container storage: the container name is already in use");
        try {
            final int code =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(code).as("the second start fails: %s", err).isNotZero();
            assertThat(HelperStandIn.started(helpers))
                    .as("it had started its broker: %s", err)
                    .isEqualTo(1);
            assertThat(HelperStandIn.anyRunning(helpers)).as("which it ends, as its own").isFalse();
            assertThat(theirs.isAlive()).as("and the other start's gate runs on").isTrue();
        } finally {
            theirs.destroyForcibly();
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            // What the start's opening cached, as the account's keyring would have kept it.
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void anUnnamedStartBesideAProjectNameThatLeavesNoRoomSaysTheProjectsNameIsTooLong(
            @TempDir Path dir) throws Exception {

        // Written by hand, a project's name of 56 characters leaves no task any room: even the
        // default name does not fit, and the start says what has to change instead of choosing.
        final String long56 = "p".repeat(56);
        final String project =
                projectFile(dir, MINIMAL.replace("name: \"uc\"", "name: \"" + long56 + "\""));

        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        project,
                        "-r",
                        long56,
                        "--dry-run");

        assertThat(code).as("%s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("the project's name is what must change")
                .contains("the project's name leaves no room for any task")
                .contains("project.yml");
        assertThat(runner.invocations())
                .as("nothing made")
                .noneMatch(command -> command.arguments().contains("create"));
    }

    @Test
    void aStartWrongTwiceAnswersOneCodeWhicheverCheckComesFirst(@TempDir Path dir)
            throws Exception {

        // An unknown -r exited 64 and a --set the project cannot read exited 2, so a start wrong
        // in both was answered by whichever check came first. Both are what was typed.
        final String project = projectFile(dir, WITH_PARAMETERS);

        final int setAlone =
                execute(context(dir, true), "task", "start", "-p", project, "--set", "nope");
        final String setSaid = err.toString();
        err.getBuffer().setLength(0);
        final int repositoryAlone =
                execute(context(dir, true), "task", "start", "-p", project, "-r", "absent");
        err.getBuffer().setLength(0);
        final int both =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        project,
                        "-r",
                        "absent",
                        "--set",
                        "nope");

        assertThat(setSaid).contains("--set nope");
        assertThat(List.of(setAlone, repositoryAlone, both))
                .as("one code for what was typed wrong: %s", setSaid)
                .containsOnly(64);
        assertThat(runner.invocations())
                .as("both refuse before anything is made")
                .noneMatch(command -> command.arguments().contains("create"));
    }

    @Test
    void aStartWhoseFirstIdRecordFailsRemovesTheContainerItMadeAndEndsItsBroker(@TempDir Path dir)
            throws Exception {

        // Rolled back through the stop of a recorded task, a start whose first id record failed
        // was refused for the record it had not written: its container stayed, recorded nowhere,
        // and the broker it had started ran on.
        final PoreloContext context = brokeredContext(dir);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, broker(helpers, true, ownPorelo).toString());
        ((StoppingCommandRunner) runner)
                .beforeCreate(
                        command -> {
                            final String container =
                                    command.arguments()
                                            .get(command.arguments().indexOf("--name") + 1);
                            try {
                                // Where the id goes, a directory with something in it: as a full
                                // filesystem, the first record fails.
                                Files.createDirectories(
                                        context.paths()
                                                .tasks()
                                                .containerState(container)
                                                .resolve(org.fuin.porelo.wire.Sidecar.RECORDED_ID)
                                                .resolve("taken"));
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        });
        try {
            final int code =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(code).as("the start fails: %s", err).isNotZero();
            assertThat(HelperStandIn.started(helpers))
                    .as("it had started its broker: %s", err)
                    .isEqualTo(1);
            assertThat(runner.lines())
                    .as("the container it made is removed by the id its create gave back")
                    .anyMatch(
                            line ->
                                    line.startsWith("podman rm")
                                            && line.contains("0123456789abcdef"));
            assertThat(HelperStandIn.anyRunning(helpers))
                    .as("and its broker is not left running: %s", err)
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aBrokeredTaskIsCreatedWithNoSocketMountedFromTheHost(@TempDir Path dir) throws Exception {

        // A socket file bind-mounted from the host is one any process of the account can replace
        // before the task starts, and the agent then sends its requests to whatever bound it.
        final PoreloContext context = brokeredContext(dir);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, broker(helpers, true, ownPorelo).toString());
        try {
            execute(
                    context,
                    "task",
                    "start",
                    "-p",
                    projectFile(dir, MINIMAL),
                    "--agent",
                    "preview",
                    "--no-gate");

            assertThat(out.toString()).as("the agent's credential was brokered").contains("vault ");
            final String create =
                    runner.lines().stream()
                            .filter(line -> line.contains("podman create"))
                            .findFirst()
                            .orElseThrow(() -> new AssertionError("no create: " + err));
            final List<String> mounted =
                    java.util.regex.Pattern.compile("--volume ([^ ]+)")
                            .matcher(create)
                            .results()
                            .map(found -> found.group(1))
                            .toList();
            assertThat(mounted).as("the mounts this reads: %s", create).isNotEmpty();
            assertThat(mounted)
                    .as("no socket is mounted into the task")
                    .noneMatch(volume -> volume.contains(".sock"));
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aStartThatLosesTheNameToAMadeTaskTakesNoneOfItsBrokerFiles(@TempDir Path dir)
            throws Exception {

        // Found nothing to bring back while the other start was still making the task, a start
        // took that start's finished claim as its own attempt and went on to its broker: it
        // deleted the other's token and started a broker over its pid file, in the
        // other's state directory, before its own create failed on the taken name.
        final PoreloContext context = brokeredContext(dir);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, broker(helpers, true, ownPorelo).toString());
        projectFile(dir, MINIMAL);
        final Path projectFile = dir.resolve("project.yml");
        final Process theirs = new ProcessBuilder("sleep", "60").start();
        try {
            assertThat(context.openerAsking(false, new PrintWriter(err)))
                    .as("the fixture opens only its own vault")
                    .isPresent();
            final TaskLaunch losing =
                    new TaskLaunch(
                            context,
                            LaunchRequest.builder()
                                    .task("shell")
                                    .projectFile(projectFile)
                                    .agentName("preview")
                                    .providerName(null)
                                    .credentialType(null)
                                    .tokenHours(8)
                                    .upstream(null)
                                    .noGate(true)
                                    .dryRun(false)
                                    .clearance("deny")
                                    .keep(false)
                                    .mode(org.fuin.porelo.wire.TaskMode.AGENT)
                                    .minutes(60)
                                    .repository("uc")
                                    .build());
            assertThat(
                            losing.startExisting(
                                    new PrintedNotices(
                                            new PrintWriter(out, true), new PrintWriter(err, true)),
                                    false))
                    .as("nothing to bring back yet: %s", err)
                    .isNull();

            // The other start, finished meanwhile: its claim made, its container up, its broker's
            // files where every start of the name writes them.
            final String container =
                    TaskRunner.of(context)
                            .containerName(ProjectReader.plain().read(projectFile), "shell");
            final String other = "f".repeat(64);
            try (var made = new TaskReservations(context).start("uc", "shell", container)) {
                TaskIdentityFixture.running(context.paths(), container, "uc", "shell", other);
                made.created(other);
            }
            final Path state = context.paths().tasks().containerState(container);
            org.fuin.porelo.wire.HelperPid.record(state.resolve("vault.pid"), theirs.toHandle());
            Files.writeString(state.resolve("vault.token"), "theirs\n");
            final java.util.Map<String, String> written = new java.util.TreeMap<>();
            for (String file : List.of("vault.pid", "vault.token")) {
                written.put(file, Files.readString(state.resolve(file)));
            }
            runner.answering(
                    "ps",
                    container + "\tUp 1 second\t\t\tuc\tguarded\tuc\t\t" + other + "\tshell\n");

            final int code =
                    losing.launch(
                                    new PrintedNotices(
                                            new PrintWriter(out, true), new PrintWriter(err, true)),
                                    running -> 0)
                            .exitCode();

            assertThat(code).as("the losing start fails: %s", err).isNotZero();
            final java.util.Map<String, String> after = new java.util.TreeMap<>();
            for (String file : written.keySet()) {
                after.put(
                        file,
                        Files.exists(state.resolve(file))
                                ? Files.readString(state.resolve(file))
                                : "(gone)");
            }
            assertThat(after)
                    .as("the other start's broker files stay as it wrote them: %s", out)
                    .isEqualTo(written);
            assertThat(HelperStandIn.started(helpers))
                    .as("and the losing start started no broker of its own there")
                    .isZero();
            assertThat(theirs.isAlive()).as("the other start's broker runs on").isTrue();
        } finally {
            theirs.destroyForcibly();
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aStartThatFailsAfterItsBrokerCameUpKillsABrokerThatIgnoresTheSignal(@TempDir Path dir)
            throws Exception {

        // Its rollback only asked: a broker that came up and ignores SIGTERM outlived the start
        // whose container then failed to start.
        final PoreloContext context = brokeredContext(dir);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, broker(helpers, true, ownPorelo, true).toString());
        runner.failing("podman start", 125, "Error: the hook refused the start");
        try {
            final int code =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(code).as("the start fails: %s", err).isNotZero();
            assertThat(HelperStandIn.started(helpers))
                    .as("its broker came up: %s", err)
                    .isEqualTo(1);
            assertThat(HelperStandIn.anyRunning(helpers))
                    .as("and is ended, though it ignores SIGTERM: %s", err)
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aHostStartRefusedForItsKeyIsRefusedAgainRatherThanResumed(@TempDir Path dir)
            throws Exception {

        // Refused once its resume record was saved and its container kept, the next start of the
        // name brought it back, without the key the host refused it for and without its token.
        final PoreloContext context = context(dir, true);
        final Path upstream = dir.resolve("upstream.git");
        git(dir, "init", "-q", "--bare", "--initial-branch=main", upstream.toString());
        final Path seed = Files.createDirectory(dir.resolve("seed"));
        git(seed, "init", "-q");
        git(seed, "commit", "-q", "--allow-empty", "-m", "initial");
        git(seed, "push", "-q", upstream.toString(), "HEAD:refs/heads/main");
        final Path person = dir.resolve("person");
        final Process keygen =
                new ProcessBuilder(
                                "ssh-keygen",
                                "-q",
                                "-t",
                                "ed25519",
                                "-N",
                                "",
                                "-f",
                                person.toString())
                        .start();
        assertThat(keygen.waitFor()).as("the fixture creates its own certifier's key").isZero();
        final String[] key = Files.readString(dir.resolve("person.pub")).strip().split(" ");
        final Path projectFile =
                PlacedFixture.place(
                        context,
                        "uc",
                        """
                        project:
                          name: uc
                          security_class: guarded
                          upstream: "file://%s"
                        image:
                          from: ubuntu:24.04
                        """
                                .formatted(upstream),
                        PlacedFixture.key("alice", key[0] + " " + key[1]));
        final Path hostFiles = Files.createDirectory(dir.resolve("hosted"));
        final OrganizationProjects projects =
                new OrganizationProjects(
                        context.paths().projects().organizationProjects(), hostFiles);
        final var document = new java.util.LinkedHashMap<String, Object>();
        document.put("project", "uc");
        document.put("revision", "host-revision");
        document.put("address", "https://forge.example/uc.git");
        document.put(
                "signing_keys",
                List.of(
                        java.util.Map.of(
                                "login", "alice",
                                "role", "member",
                                "key", key[0] + " " + key[1],
                                "valid_from", "2000-01-01",
                                "valid_until", "2999-01-01")));
        document.put("host", "build");
        Files.writeString(
                hostFiles.resolve("uc.json"), org.fuin.porelo.contracts.base.Json.write(document));
        final Path hostHelper = Files.writeString(dir.resolve("host-person"), "");
        HostKinds.record(context.paths().hostDirectory(), "host");
        assertThat(context.vault().exists())
                .as("no vault here, so no task's key can be kept")
                .isFalse();
        final java.util.concurrent.atomic.AtomicReference<String> named =
                new java.util.concurrent.atomic.AtomicReference<>();
        ((StoppingCommandRunner) runner)
                .beforeCreate(
                        command ->
                                named.set(
                                        command.arguments()
                                                .get(command.arguments().indexOf("--name") + 1)));
        final Path socket = dir.resolve("person.sock");
        try (TestSshAgent agents = new TestSshAgent()) {
            agents.start(socket);
            final ProcessBuilder add = new ProcessBuilder("ssh-add", "-q", person.toString());
            add.environment().put("SSH_AUTH_SOCK", socket.toString());
            assertThat(add.start().waitFor())
                    .as("the fixture's agent holds its certifier")
                    .isZero();
            final LaunchRequest launchRequest =
                    LaunchRequest.builder()
                            .task("shell")
                            .projectFile(projectFile)
                            .agentName(null)
                            .providerName(null)
                            .credentialType(null)
                            .tokenHours(8)
                            .upstream(null)
                            .noGate(false)
                            .dryRun(false)
                            .clearance("deny")
                            .keep(false)
                            .minutes(60)
                            .repository("uc")
                            .build();
            final java.util.function.Supplier<TaskLaunch> launch =
                    () ->
                            new TaskLaunch(
                                    context,
                                    launchRequest,
                                    new StartSteps(step -> {}),
                                    HostKinds.reading(context, hostHelper),
                                    socket,
                                    projects,
                                    context::agents,
                                    LaunchOptions.builder(launchRequest).centralUpToDate().build());

            final int first =
                    launch.get()
                            .launch(
                                    new PrintedNotices(
                                            new PrintWriter(out, true), new PrintWriter(err, true)),
                                    running -> 0)
                            .exitCode();
            assertThat(first)
                    .as("the host refuses a task whose key is not kept: %s", err)
                    .isEqualTo(65);
            // As podman lists it now, made by that start under the id the fake's create gives:
            // kept, it is there to bring back; removed, podman no longer lists it.
            assertThat(named.get()).as("the refused start had made its container").isNotNull();
            runner.answering(
                    "ps",
                    named.get()
                            + "\tExited (0) 1 second ago\t\t\tuc\tguarded\tuc\t\t"
                            + "0123456789abcdef"
                            + "\tshell\n");

            final TaskLaunch again = launch.get();
            final LaunchExisting existing =
                    again.startExisting(
                            new PrintedNotices(
                                    new PrintWriter(out, true), new PrintWriter(err, true)),
                            false);
            final int second =
                    existing != null
                            ? existing.code()
                            : again.launch(
                                            new PrintedNotices(
                                                    new PrintWriter(out, true),
                                                    new PrintWriter(err, true)),
                                            running -> 0)
                                    .exitCode();

            assertThat(second)
                    .as("the second start is refused as the first was, not resumed: %s", err)
                    .isEqualTo(65);
            assertThat(runner.lines().stream().filter(line -> line.startsWith("podman create")))
                    .as("each start made its own container, and none brought the refused one back")
                    .hasSize(2);
        } finally {
            TaskLifecycle.stopHelpers(shellState(context));
        }
    }

    @Test
    void aShellTaskWhoseAgentSetupFailsStillStarts(@TempDir Path dir) throws IOException {

        // Porelo starts no agent in a shell, so the failure is said and the shell comes up.
        final PoreloContext context = countingContext(dir);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/preview.yaml.setup-fails"), "");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--attach",
                        "shell");

        assertThat(started).as("started: %s", err).isZero();
        assertThat(err.toString())
                .contains("could not prepare the agent's files")
                .doesNotContain("is started attended");
        assertThat(execCalls).as("the shell it went into").hasSize(1);
    }

    @Test
    void aStartWithoutAnAgentSelectsNoneAndPreparesNoAgentFiles(@TempDir Path dir)
            throws IOException {

        // The machine's one agent fails its setup, so a start that prepared its files would say so.
        final PoreloContext context = countingContext(dir);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/preview.yaml.setup-fails"), "");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--no-gate",
                        "--no-agent");

        assertThat(started).as("started: %s", err).isZero();
        assertThat(err.toString())
                .as("no agent's files are prepared")
                .doesNotContain("could not prepare the agent's files");
        assertThat(out.toString() + err).as("no agent is chosen").doesNotContain("agent preview");
        assertThat(execCalls).as("the shell it went into").hasSize(1);
    }

    @Test
    void aStoppedTaskBroughtBackTakesTheNumberItWasStartedWithAndRefusesAnother(@TempDir Path dir)
            throws IOException {

        // Its record keeps the number; saying it again changes nothing, and is no mistake.
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordSubagents(context, "preview", 2);

        final int other =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--subagents",
                        "3",
                        "--detach");

        assertThat(other).as(err.toString()).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the number it keeps")
                .contains("was started with --subagents 2");
        assertThat(runner.lines())
                .as("nothing is resumed for a number it would not take")
                .noneMatch(line -> line.contains("podman start"));

        err.getBuffer().setLength(0);
        final int before = runner.lines().size();
        execute(
                context,
                "task",
                "start",
                "shell",
                "-p",
                projectFile(dir, MINIMAL),
                "--subagents",
                "2",
                "--detach");

        assertThat(err.toString())
                .as("its own number is taken")
                .doesNotContain("was started with --subagents");
        assertThat(runner.lines().subList(before, runner.lines().size()))
                .as("brought back with its own number: its container is asked for")
                .anyMatch(line -> line.contains("container inspect"));
    }
}
