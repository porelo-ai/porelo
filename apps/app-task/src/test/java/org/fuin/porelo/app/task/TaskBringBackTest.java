package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link TaskBringBack} alone, one case of its answer at a time: over a machine whose podman
 * is a fake and a launch whose ports are fakes.
 */
class TaskBringBackTest {

    private static final String CONTAINER = "porelo-p-work";

    private static final String STOPPED =
            CONTAINER + "\tExited (0)\t\t\tp\tguarded\tp\t\tc0ffeec0ffee\n";

    private static final String UP = STOPPED.replace("Exited (0)", "Up 4 minutes");

    private static final String PROJECT =
            """
            project: {name: p, security_class: guarded}
            image: {from: 'ubuntu:24.04'}
            """;

    /** A runtime that answers its version and the listed task's container id. */
    private final FakeCommandRunner runner =
            new FakeCommandRunner() {
                @Override
                public org.fuin.porelo.core.process.CommandResult run(
                        final org.fuin.porelo.core.process.Command command) {
                    final var answer = super.run(command);
                    if (command.describe().contains("podman stop")) {
                        // From here on the runtime says of it what it says of a stopped one.
                        answering("ps", STOPPED);
                        answering("{{.State.Status}}", "exited\n");
                    }
                    return answer;
                }
            }.answering("podman version", "5.8.1").answering("{{.Id}}", "c0ffeec0ffee");

    private final Notices notices = new Notices();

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

    private PoreloContext context(final Path dir) {
        return context(dir, org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private PoreloContext context(
            final Path dir, final org.fuin.porelo.runtime.container.RuntimeFactory runtimes) {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        return new PoreloContext(
                        runner,
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> {
                            throw new AssertionError("a task brought back must never attach");
                        })
                .withRuntimes(runtimes);
    }

    private static LaunchParts parts() {
        return new LaunchParts(
                Optional::empty,
                () -> (peer, text) -> Optional.empty(),
                ProjectReader.plain()::read,
                name -> new ProjectSource.Found(ProjectSource.Outcome.UNKNOWN, null, ""),
                (task, project) -> {
                    throw new AssertionError("a plain name asks nothing");
                },
                (project, task) -> Optional.empty(),
                org.fuin.porelo.core.feature.FeatureLocks.at(
                        java.nio.file.Path.of("/nonexistent-porelo-features")),
                () -> false);
    }

    private BringBackOutcome bring(
            final PoreloContext context,
            final LaunchRequest request,
            final Ports ports,
            final boolean goingIn) {
        ports.request = request;
        return new TaskBringBack(parts(), context, request, ports).bringBack(notices, goingIn);
    }

    private BringBackOutcome bringWithRunEnded(
            final PoreloContext context,
            final LaunchRequest request,
            final Ports ports,
            final boolean ended) {
        ports.request = request;
        return new TaskBringBack(parts(), context, request, ports, container -> ended)
                .bringBack(notices, false);
    }

    @Test
    void aKeyDrawnAheadNamesANewTaskSoNothingIsBroughtBack(@TempDir final Path dir)
            throws Exception {
        final Ports ports = new Ports();
        ports.certifiedAhead = true;

        final BringBackOutcome outcome = bring(context(dir), request(dir).build(), ports, false);

        assertThat(outcome).isEqualTo(new BringBackOutcome.NotThere());
        assertThat(ports.credentialRefusals).containsExactly((TaskLaunch.CredentialRefusal) null);
        assertThat(notices.lines).isEmpty();
    }

    @Test
    void aDryRunTouchesNothingAndHasNothingToBringBack(@TempDir final Path dir) throws Exception {
        final Ports ports = new Ports();

        final BringBackOutcome outcome =
                bring(context(dir), request(dir).dryRun(true).build(), ports, false);

        assertThat(outcome).isEqualTo(new BringBackOutcome.NotThere());
        assertThat(runner.lines()).as("nothing asked of the runtime").isEmpty();
        assertThat(ports.reserved).isEmpty();
        assertThat(ports.released).isEqualTo(1);
    }

    @Test
    void aTaskTheRuntimeDoesNotListIsNothingToBringBack(@TempDir final Path dir) throws Exception {
        final Ports ports = new Ports();
        runner.answering("ps", "");

        final BringBackOutcome outcome = bring(context(dir), request(dir).build(), ports, false);

        assertThat(outcome).isEqualTo(new BringBackOutcome.NotThere());
        assertThat(ports.reserved).isEmpty();
        assertThat(notices.lines).isEmpty();
    }

    @Test
    void aBranchGivenToATaskThatComesBackIsRefusedAsKeptAsMade(@TempDir final Path dir)
            throws Exception {
        final Ports ports = new Ports();
        runner.answering("ps", STOPPED);

        final BringBackOutcome outcome =
                bring(context(dir), request(dir).branch("feature/x").build(), ports, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.TASK_KEPT_AS_MADE, null));
        assertThat(((BringBackOutcome.Answered) outcome).code()).isEqualTo(64);
        assertThat(notices.lines)
                .containsExactly(
                        "porelo: "
                                + CONTAINER
                                + " was started with its branch, which stays as it was; start a"
                                + " new task for another branch");
        assertThat(ports.reserved).as("its name was reserved first").containsExactly(CONTAINER);
        assertThat(ports.released).as("and let go of").isEqualTo(1);
    }

    // Harm: a person believes a directory was mounted into a task that is there already.
    @Test
    void aDirectoryGivenToATaskThatIsThereIsRefusedNamingIt(@TempDir final Path dir)
            throws Exception {
        final Ports ports = new Ports();
        runner.answering("ps", STOPPED);
        final LaunchRequest request =
                request(dir)
                        .hostDirectory(new LaunchRequest.HostDirectoryAsked("/srv/shared", true))
                        .build();

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> bring(context(dir), request, ports, false))
                .isInstanceOfSatisfying(
                        org.fuin.porelo.app.base.BadRequest.class,
                        bad -> assertThat(bad.field()).isEqualTo("hostDirectory"));

        assertThat(ports.reserved).as("nothing of the task is touched").isEmpty();
    }

    @Test
    void aTaskListedUnderAnotherProjectIsRefusedAsOfAnotherProject(@TempDir final Path dir)
            throws Exception {
        final Ports ports = new Ports();
        runner.answering("ps", STOPPED.replace("\tp\tguarded", "\tother\tguarded"));

        final BringBackOutcome outcome = bring(context(dir), request(dir).build(), ports, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.TASK_OF_ANOTHER_PROJECT, null));
        assertThat(notices.lines)
                .containsExactly(
                        "porelo: porelo-p-work is a task of project 'other', not of 'p': the two"
                                + " names meet. Give this task another name");
    }

    @Test
    void aPlaceThatMovedIsRefusedAsChangedRightsOrBrokenParts(@TempDir final Path dir)
            throws Exception {
        final Ports ports = new Ports();
        ports.broughtBackAt = "it has no record of what it may do";
        runner.answering("ps", STOPPED);

        final BringBackOutcome outcome = bring(context(dir), request(dir).build(), ports, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.RIGHTS_CHANGED, null));
        assertThat(notices.lines)
                .containsExactly("porelo: " + CONTAINER + ": it has no record of what it may do");
    }

    @Test
    void aStoppedTaskWhoseHooksAreNotRegisteredIsRefusedAsAMachineThatCannotRunTasks(
            @TempDir final Path dir) throws Exception {
        final Ports ports = new Ports();
        ports.hooksReady = false;
        runner.answering("ps", STOPPED);

        final BringBackOutcome outcome = bring(context(dir), request(dir).build(), ports, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.MACHINE_UNSUPPORTED, null));
        assertThat(notices.lines).as("the port said why").isEmpty();
    }

    @Test
    void aStoppedTaskOverARuntimeThatCannotStartItAgainIsRefusedBeforeAnythingOfItIsTouched(
            @TempDir final Path dir) throws Exception {
        final Ports ports = new Ports();
        runner.answering("ps", STOPPED);
        final PoreloContext context =
                context(
                        dir,
                        org.fuin.porelo.runtime.TestRuntimes.withoutRestarts(
                                org.fuin.porelo.runtime.TestRuntimes.HOLDING));
        // Saved, as a restart of the machine leaves it, with tokens it was never kept with: read,
        // it would be answered as a task from before the restart.
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        List.of("porelo", "gate", "serve"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(Files.createDirectories(context.paths().tasks().taskRecord(CONTAINER)));

        final BringBackOutcome outcome = bring(context, request(dir).build(), ports, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.MACHINE_UNSUPPORTED, null));
        assertThat(((BringBackOutcome.Answered) outcome).code()).isEqualTo(69);
        assertThat(notices.lines).containsExactly("porelo: " + TaskBringBack.RESTART_UNSUPPORTED);
        assertThat(ports.reserved).as("not reserved, so no ended run settled").isEmpty();
        assertThat(ports.credentialsAsked).as("no credential checked").isZero();
        assertThat(ports.informed).as("no mailbox or guide written").isEmpty();
        assertThat(ports.begun).as("no run begun").isEmpty();
        assertThat(context.paths().tasks().containerState(CONTAINER))
                .as("nothing put back, nothing enrolled")
                .doesNotExist();
        assertThat(runner.lines()).noneMatch(line -> line.contains(" start "));
    }

    @Test
    void aRunningTaskOverARuntimeThatCannotStartOneAgainIsStillAnsweredRunning(
            @TempDir final Path dir) throws Exception {
        // Harm: a person going into a task that runs is refused only because a stopped one could
        // not be started again.
        final Ports ports = new Ports();
        runner.answering("ps", UP);
        final PoreloContext context =
                context(
                        dir,
                        org.fuin.porelo.runtime.TestRuntimes.withoutRestarts(
                                org.fuin.porelo.runtime.TestRuntimes.HOLDING));

        final BringBackOutcome outcome = bring(context, request(dir).build(), ports, true);

        assertThat(outcome).isEqualTo(new BringBackOutcome.Running(CONTAINER, "p", 0, null));
    }

    @Test
    void aStoppedTaskOverARuntimeWithoutAGuaranteeIsRefusedBeforeAnythingOfItIsTouched(
            @TempDir final Path dir) throws Exception {
        final Ports ports = new Ports();
        runner.answering("ps", STOPPED);
        final PoreloContext context =
                context(
                        dir,
                        org.fuin.porelo.runtime.TestRuntimes.lacking(
                                org.fuin.porelo.runtime.container.Guarantee.PROCESS_LIMIT));
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        List.of("porelo", "gate", "serve"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(Files.createDirectories(context.paths().tasks().taskRecord(CONTAINER)));

        final BringBackOutcome outcome = bring(context, request(dir).build(), ports, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.MACHINE_UNSUPPORTED, null));
        assertThat(((BringBackOutcome.Answered) outcome).code()).isEqualTo(69);
        assertThat(notices.lines)
                .containsExactly(
                        "porelo: this machine's container runtime does not give every task what"
                                + " Porelo counts on: a process limit");
        assertThat(ports.reserved).as("not reserved, so no ended run settled").isEmpty();
        assertThat(ports.credentialsAsked).as("no credential checked").isZero();
        assertThat(ports.informed).as("no mailbox or guide written").isEmpty();
        assertThat(ports.begun).as("no run begun").isEmpty();
        assertThat(context.paths().tasks().containerState(CONTAINER))
                .as("nothing put back, nothing enrolled")
                .doesNotExist();
        assertThat(runner.lines()).noneMatch(line -> line.contains(" start "));
    }

    @Test
    void aStoppedTaskOverARuntimeWithoutTheProcessRoleIsRefusedBeforeAnythingOfItIsTouched(
            @TempDir final Path dir) throws Exception {
        final Ports ports = new Ports();
        runner.answering("ps", STOPPED);
        final PoreloContext context =
                context(dir, org.fuin.porelo.runtime.TestRuntimes.withoutProcesses());
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        List.of("porelo", "gate", "serve"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(Files.createDirectories(context.paths().tasks().taskRecord(CONTAINER)));

        final BringBackOutcome outcome = bring(context, request(dir).build(), ports, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.MACHINE_UNSUPPORTED, null));
        assertThat(((BringBackOutcome.Answered) outcome).code()).isEqualTo(69);
        assertThat(notices.lines)
                .containsExactly(
                        "porelo: starting a task again needs the container runtime's process"
                                + " role, which this machine's runtime does not have: its tasks"
                                + " do not run as processes of this machine");
        assertThat(ports.reserved).as("not reserved, so no ended run settled").isEmpty();
        assertThat(ports.credentialsAsked).as("no credential checked").isZero();
        assertThat(ports.informed).as("no mailbox or guide written").isEmpty();
        assertThat(ports.begun).as("no run begun").isEmpty();
        assertThat(context.paths().tasks().containerState(CONTAINER))
                .as("nothing put back, nothing enrolled")
                .doesNotExist();
        assertThat(runner.lines()).noneMatch(line -> line.contains(" start "));
    }

    @Test
    void aRunningTaskOverARuntimeWithoutAGuaranteeIsStillAnsweredRunning(@TempDir final Path dir)
            throws Exception {
        // Harm: a person going into a task that runs is refused only because a stopped one could
        // not come back.
        final Ports ports = new Ports();
        runner.answering("ps", UP);
        final PoreloContext context =
                context(
                        dir,
                        org.fuin.porelo.runtime.TestRuntimes.lacking(
                                org.fuin.porelo.runtime.container.Guarantee.PROCESS_LIMIT));

        final BringBackOutcome outcome = bring(context, request(dir).build(), ports, true);

        assertThat(outcome).isEqualTo(new BringBackOutcome.Running(CONTAINER, "p", 0, null));
    }

    @Test
    void aResumeOverARuntimeWithoutAGuaranteeRefusesAsAnUnsupportedMachine() {
        assertThat(TaskBringBack.resumeRefusal(TaskControl.Outcome.GUARANTEE_MISSING))
                .isEqualTo(StartRefusal.MACHINE_UNSUPPORTED);
        assertThat(TaskBringBack.resumeAnswer("c", "p", 69, TaskControl.Outcome.GUARANTEE_MISSING))
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                "c", "p", StartRefusal.MACHINE_UNSUPPORTED, null));
    }

    @Test
    void aResumeOverARuntimeThatCannotStartATaskAgainRefusesAsAnUnsupportedMachine() {
        assertThat(TaskBringBack.resumeRefusal(TaskControl.Outcome.RESTART_UNSUPPORTED))
                .isEqualTo(StartRefusal.MACHINE_UNSUPPORTED);
        assertThat(
                        TaskBringBack.resumeAnswer(
                                "c", "p", 69, TaskControl.Outcome.RESTART_UNSUPPORTED))
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                "c", "p", StartRefusal.MACHINE_UNSUPPORTED, null));
    }

    @Test
    void aStoppedTaskAHeldStartWouldRunIsRefusedForTheHold(@TempDir final Path dir)
            throws Exception {
        final Ports ports = new Ports();
        ports.held = "starts are held since the machine restarted";
        ports.unattended = true;
        runner.answering("ps", STOPPED);

        final BringBackOutcome outcome =
                bring(context(dir), request(dir).prompt("go on").build(), ports, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.STARTS_HELD, null));
        assertThat(notices.lines)
                .containsExactly("porelo: starts are held since the machine restarted");
    }

    // Harm: a task brought back over the person's bound, and the kernel ends another one's agent.
    @Test
    void aStoppedTaskThatDoesNotFitThePersonsMemoryIsRefusedAfterTheHoldAndBeforeItsCredentials(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        shortOfMemory(context);
        Files.createDirectories(context.paths().tasks().containerState(CONTAINER));
        final Ports ports = new Ports();
        ports.credentials = StartRefusal.VAULT_LOCKED;
        runner.answering("ps", STOPPED);

        assertThat(bring(context, request(dir).build(), ports, false))
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.MEMORY_SHORT, null));
        assertThat(notices.lines).singleElement().asString().contains("100 MiB are free");
        assertThat(runner.lines()).noneMatch(line -> line.contains(" start "));

        ports.held = "starts are held since the machine restarted";
        ports.unattended = true;
        assertThat(bring(context, request(dir).prompt("go on").build(), ports, false))
                .as("a hold is asked first")
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.STARTS_HELD, null));
    }

    // Harm: a person stops a task to make room for one that can never come back.
    @Test
    void aStoppedTaskThatCanNeverComeBackAnswersThatThoughMemoryIsShort(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        shortOfMemory(context);
        final Ports ports = new Ports();
        runner.answering("ps", STOPPED);
        final BringBackOutcome predates =
                new BringBackOutcome.PredatesRestart(
                        CONTAINER, "p", 69, StartRefusal.TASK_PREDATES_RESTART);

        assertThat(bring(context, request(dir).build(), ports, false))
                .as("a restart took its state and nothing was saved")
                .isEqualTo(predates);

        final Path saved = Files.createDirectories(context.paths().tasks().taskRecord(CONTAINER));
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        List.of("porelo", "gate", "serve"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(saved);
        assertThat(bring(context, request(dir).build(), ports, false))
                .as("its tokens were never kept")
                .isEqualTo(predates);
        assertThat(String.join("\n", notices.lines)).doesNotContain("stop a task");
    }

    // Harm: as above; its word to run ended, which no free memory brings back.
    @Test
    void aStoppedTaskWhoseCertificateEndedAnswersThatThoughMemoryIsShort(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        shortOfMemory(context);
        final Ports ports = new Ports();
        runner.answering("ps", STOPPED);
        org.fuin.porelo.app.model.TaskState.certifiedUntil(
                Files.createDirectories(context.paths().tasks().containerState(CONTAINER)),
                java.time.Instant.parse("2026-01-02T03:04:05Z"));
        ports.unattended = true;
        assertThat(bring(context, request(dir).prompt("go on").build(), ports, false))
                .as("its certificate ended")
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.CERTIFICATION_REFUSED, null));
        assertThat(String.join("\n", notices.lines)).doesNotContain("stop a task");
    }

    @Test
    void aResumeRefusedForMemoryIsAnsweredAsAStartIs() {
        assertThat(TaskBringBack.resumeRefusal(TaskControl.Outcome.MEMORY_SHORT))
                .isEqualTo(StartRefusal.MEMORY_SHORT);
    }

    /** Gives the person a bound of 8 GiB with 100 MiB of it free. */
    private static void shortOfMemory(final PoreloContext context) throws IOException {
        final Path slice =
                Files.createDirectories(
                        context.paths()
                                .xdg()
                                .data()
                                .resolve(
                                        "host/sys/fs/cgroup/user.slice/user-"
                                                + XdgPaths.uid()
                                                + ".slice"));
        final long mib = 1024L * 1024;
        Files.writeString(slice.resolve("memory.max"), 8192 * mib + "\n");
        Files.writeString(slice.resolve("memory.current"), 8092 * mib + "\n");
        Files.writeString(slice.resolve("memory.stat"), "file 0\nshmem 0\nslab_reclaimable 0\n");
    }

    @Test
    void aHoldSetWhileAStoppedTaskIsBroughtBackKeepsItsContainerFromStarting(
            @TempDir final Path dir) throws Exception {
        final Ports ports = new Ports();
        ports.unattended = true;
        ports.heldFromSecondLook = "held after an emergency stop";
        runner.answering("ps", STOPPED);

        final BringBackOutcome outcome =
                bring(context(dir), request(dir).prompt("go on").build(), ports, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.STARTS_HELD, null));
        assertThat(ports.heldLooks).as("looked again right before the start").isEqualTo(2);
        assertThat(runner.lines()).noneMatch(line -> line.contains(" start "));
    }

    // Going into a stopped task still starts it, so down applies to an attended bring-back.
    @Test
    void anAttendedBringBackIsRefusedWhileDownStands(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Ports ports = new Ports();
        ports.holds = new StartsHolds(context);
        ports.holds.changeHost(java.util.Set.of(StartsHolds.DOWN), java.util.Set.of());
        runner.answering("ps", STOPPED);

        final BringBackOutcome outcome = bring(context, request(dir).build(), ports, true);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.STARTS_HELD, null));
        assertThat(notices.lines)
                .singleElement()
                .asString()
                .contains("the host is being taken down", "starts go on after its up");
        assertThat(runner.lines()).noneMatch(line -> line.contains(" start "));
    }

    @Test
    void anAttendedBringBackChecksDownAgainBeforeResume(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Ports ports = new Ports();
        ports.holds = new StartsHolds(context);
        ports.downOnSecondLook = true;
        runner.answering("ps", STOPPED);

        final BringBackOutcome outcome = bring(context, request(dir).build(), ports, true);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.STARTS_HELD, null));
        assertThat(ports.heldLooks).isEqualTo(2);
        assertThat(runner.lines()).noneMatch(line -> line.contains(" start "));
    }

    @Test
    void aStoppedTaskWhoseCredentialsAreRefusedAnswersTheReasonTheyGave(@TempDir final Path dir)
            throws Exception {
        final Ports ports = new Ports();
        ports.credentials = StartRefusal.VAULT_LOCKED;
        runner.answering("ps", STOPPED);

        final BringBackOutcome outcome = bring(context(dir), request(dir).build(), ports, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.VAULT_LOCKED, null));
        assertThat(notices.lines).as("the port said why").isEmpty();
    }

    @Test
    void aTaskNameAnotherStartHoldsIsRefusedAsTaken(@TempDir final Path dir) throws Exception {
        final Ports ports = new Ports();
        ports.taken =
                new TaskReservations.ContainerNameTaken(
                        "porelo-w_x", "web-app", "x", "web", "first");
        runner.answering("ps", STOPPED);

        final BringBackOutcome outcome = bring(context(dir), request(dir).build(), ports, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                "porelo-w_x", "web-app", StartRefusal.NAME_TAKEN, null));
        assertThat(ports.nameTaken).isSameAs(ports.taken);
        assertThat(ports.released).isEqualTo(1);
        assertThat(notices.lines).hasSize(1);
    }

    @Test
    void aRunningTaskAPersonGoesIntoIsAnsweredRunningWithNothingSaid(@TempDir final Path dir)
            throws Exception {
        final Ports ports = new Ports();
        runner.answering("ps", UP);

        final BringBackOutcome outcome = bring(context(dir), request(dir).build(), ports, true);

        assertThat(outcome).isEqualTo(new BringBackOutcome.Running(CONTAINER, "p", 0, null));
        assertThat(((BringBackOutcome.Answered) outcome).action()).isEqualTo("RUNNING");
        assertThat(notices.lines).isEmpty();
    }

    @Test
    void aRunningTaskNobodyGoesIntoIsRefusedAsRunningAndSaysHowToGoIn(@TempDir final Path dir)
            throws Exception {
        final Ports ports = new Ports();
        runner.answering("ps", UP);

        final BringBackOutcome outcome =
                bringWithRunEnded(context(dir), request(dir).build(), ports, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.TASK_RUNNING, "RUNNING"));
        assertThat(((BringBackOutcome.Answered) outcome).code()).isEqualTo(65);
        assertThat(notices.lines)
                .containsExactly(
                        "porelo: " + CONTAINER + " is already running",
                        "       go into it with 'porelo task attach " + CONTAINER + "'.");
    }

    @Test
    void aRunningTaskWhoseRunEndedIsRefusedWithTheWayToRunItAgain(@TempDir final Path dir)
            throws Exception {
        final Ports ports = new Ports();
        runner.answering("ps", UP);

        final BringBackOutcome outcome =
                bringWithRunEnded(context(dir), request(dir).build(), ports, true);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.TASK_RUNNING, "RUNNING"));
        assertThat(notices.lines)
                .containsExactly(
                        "porelo: "
                                + CONTAINER
                                + " is up and its agent's run has ended; start it again with"
                                + " --prompt to run it,",
                        "       or go into it with 'porelo task attach " + CONTAINER + "'.");
    }

    @Test
    void aRunningTaskWhoseRunEndedAndWhoseStartCarriesAPromptRunsAgainAndKeepsItsName(
            @TempDir final Path dir) throws Exception {
        final Ports ports = new Ports();
        runner.answering("ps", UP);

        final BringBackOutcome outcome =
                bringWithRunEnded(context(dir), request(dir).prompt("go on").build(), ports, true);

        assertThat(outcome).isEqualTo(new BringBackOutcome.Rerun(CONTAINER, "p"));
        assertThat(((BringBackOutcome.Answered) outcome).action()).isEqualTo("RERUN");
        assertThat(ports.released).as("the reservation is kept until the run has begun").isZero();
        assertThat(notices.lines).isEmpty();
    }

    // Harm: the person starts a guarded review, and an online task that took its name in between
    // sends its comments at once.
    @Test
    void aTaskOtherThanTheOneCheckedIsNotBroughtBack(@TempDir final Path dir) throws Exception {
        final TaskParts parts = TaskParts.anothersWork(java.util.Set.of(Right.REPLY));
        final java.util.Map<String, SecurityClass> classes =
                java.util.Map.of("guarded", SecurityClass.GUARDED, "online", SecurityClass.ONLINE);
        final String id = "c0ffee".repeat(10) + "abcd";
        final java.util.Map<String, Changing> changes = new java.util.LinkedHashMap<>();
        changes.put(
                "replaced",
                record -> org.fuin.porelo.wire.Sidecar.recordId(record, "a".repeat(64)));
        changes.put(
                "of the other class",
                record ->
                        new WorkTarget(
                                        WorkTarget.Kind.FORGE,
                                        "https://forge.example/acme/p.git",
                                        "",
                                        classes.get("online"))
                                .writeTo(record));
        changes.put(
                "without a class",
                record ->
                        Files.writeString(
                                record.resolve(WorkTarget.FILE),
                                "{\"kind\":\"FORGE\",\"address\":\"a\",\"branch\":\"\"}"));
        changes.put(
                "with other rights",
                record ->
                        RunPlace.recordParts(
                                record,
                                TaskParts.anothersWork(java.util.Set.of(Right.REPLY, Right.PUSH))));
        changes.put("unchanged", record -> {});
        for (final var change : changes.entrySet()) {
            final Path own = Files.createDirectory(dir.resolve(change.getKey().replace(' ', '-')));
            final PoreloContext context = context(own);
            final Path record =
                    Files.createDirectories(context.paths().tasks().taskRecord(CONTAINER));
            org.fuin.porelo.wire.Sidecar.recordId(record, id);
            new WorkTarget(WorkTarget.Kind.FORGE, "https://forge.example/acme/p.git", "")
                    .writeTo(record);
            RunPlace.recordParts(record, parts);
            final Ports ports = new Ports();
            ports.again = new CheckedTask(id, classes.get("guarded"), parts);
            ports.beforeReserved =
                    () -> {
                        try {
                            change.getValue().in(record);
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                    };
            runner.answering("ps", UP);

            final BringBackOutcome outcome =
                    bringWithRunEnded(context, request(own).prompt("go on").build(), ports, true);

            assertThat(ports.reserved).as(change.getKey()).containsExactly(CONTAINER);
            assertThat(outcome)
                    .as(change.getKey())
                    .isEqualTo(
                            "unchanged".equals(change.getKey())
                                    ? new BringBackOutcome.Rerun(CONTAINER, "p")
                                    : new BringBackOutcome.Refused(
                                            CONTAINER, "p", StartRefusal.RIGHTS_CHANGED, null));
        }
    }

    // Harm: a new task is made, with rights nobody chose, for a review that was to run again.
    @Test
    void aCheckedTaskThatIsGoneIsRefusedAndNotMadeAnew(@TempDir final Path dir) throws Exception {
        final Ports ports = new Ports();
        ports.again =
                new CheckedTask(
                        "a".repeat(64),
                        SecurityClass.GUARDED,
                        TaskParts.anothersWork(java.util.Set.of(Right.REPLY)));
        runner.answering("ps", "");

        assertThat(bring(context(dir), request(dir).prompt("go on").build(), ports, false))
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.RIGHTS_CHANGED, null));
        assertThat(notices.lines).singleElement().asString().contains("was removed");
    }

    /** What happens to a task's record while its start is checked. */
    @FunctionalInterface
    private interface Changing {
        void in(Path record) throws IOException;
    }

    // Harm: a review that is run again reads the pull request as it was, and what the person left
    // undecided stays held without a word.
    @Test
    void aRunAtAPlaceThatEndedInAContainerStillUpIsBegunAnewFromAStop(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final String place = "https://forge.example/acme/p/pull/7";
        atPullRequest(context, place);
        final var holds =
                new org.fuin.porelo.gate.review.HoldJournal(context.paths().gate().reviewHolds());
        holdAt(holds, CONTAINER, place, "a".repeat(40), 1);
        final Ports ports = ranAgain();
        // The vault shuts once the start was let through: asked again, the review stays stopped.
        ports.credentials = StartRefusal.VAULT_LOCKED;
        runner.answering("{{.State.Status}}", "running\n");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        for (final Path own : List.of(context.paths().tasks().taskRecord(CONTAINER), state)) {
            org.fuin.porelo.wire.Sidecar.recordId(
                    Files.createDirectories(own), "c0ffee".repeat(10) + "abcd");
            new org.fuin.porelo.wire.Sidecar(
                            org.fuin.porelo.wire.Sidecar.VERSION,
                            "p",
                            "guarded",
                            "ruleset.nft",
                            "porelo",
                            state.toString(),
                            "work",
                            null,
                            null,
                            org.fuin.porelo.wire.LimitFactors.DEFAULT,
                            org.fuin.porelo.wire.Sidecar.NETWORK)
                    .writeTo(own.resolve("sidecar.json"));
        }

        final BringBackOutcome outcome =
                bringWithRunEnded(context, request(dir).prompt("go on").build(), ports, true);

        assertThat(outcome).isNotInstanceOf(BringBackOutcome.Rerun.class);
        assertThat(runner.lines())
                .as("answered %s, said %s", outcome, notices.lines)
                .anyMatch(line -> line.contains("podman stop"));
        assertThat(ports.reserved)
                .as("answered %s, said %s", outcome, notices.lines)
                .containsExactly(CONTAINER, CONTAINER);
        assertThat(ports.servingAsked).as("asked before it was stopped").isOne();
        assertThat(ports.credentialsAsked).as("and not again on the way back").isZero();
        assertThat(notices.lines.toString())
                .as("its own reservation is no other task's")
                .doesNotContain("task itself;");
    }

    /** Harm: the last run's end and result are gone although nothing was started in their place. */
    @Test
    void aRunAgainRefusedForItsCredentialLeavesTheLastRunAsItWas(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Ports ports = ranAgain();
        ports.serving = StartRefusal.SIGN_IN_NEEDED;
        final Path state = lastRunUnsettled(context);
        final Map<String, String> before = files(dir.resolve("state"), dir.resolve("run"));

        final BringBackOutcome outcome =
                bringWithRunEnded(context, request(dir).prompt("go on").build(), ports, true);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.SIGN_IN_NEEDED, null));
        assertThat(((BringBackOutcome.Answered) outcome).code()).isEqualTo(69);
        assertThat(files(dir.resolve("state"), dir.resolve("run")))
                .as("every file of the task in %s", state)
                .isEqualTo(before);
        assertThat(ports.placesMoved).as("nor is its place written").isZero();
        assertThat(ports.reserved).as("asked under the reservation").containsExactly(CONTAINER);
        assertThat(ports.released).isEqualTo(1);
    }

    /** Harm: an agent works to its end on a word that has ended, and its gate refuses the push. */
    @Test
    void aRunAgainInAContainerStillUpIsRefusedOnceTheCertificateEnded(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Ports ports = ranAgain();
        final Path state = lastRunUnsettled(context);
        org.fuin.porelo.app.model.TaskState.certifiedUntil(
                state, java.time.Instant.parse("2026-01-02T03:04:05Z"));
        final Map<String, String> before = files(dir.resolve("state"), dir.resolve("run"));
        final LaunchRequest request = request(dir).prompt("go on").build();

        assertThat(bringWithRunEnded(context, request, ports, true))
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.CERTIFICATION_REFUSED, null));
        assertThat(String.join("\n", notices.lines))
                .contains("ended at 2026-01-02T03:04:05Z")
                .contains("porelo task certify " + CONTAINER);
        assertThat(files(dir.resolve("state"), dir.resolve("run")))
                .as("every file of the task in %s", state)
                .isEqualTo(before);

        new org.fuin.porelo.app.model.TaskState(context)
                .certified(CONTAINER, java.time.Instant.now().plusSeconds(3600));
        assertThat(bringWithRunEnded(context, request, ports, true))
                .as("certified anew")
                .isEqualTo(new BringBackOutcome.Rerun(CONTAINER, "p"));
    }

    /** Harm: as above, where the certificate ends while the start waits for a sign-in. */
    @Test
    void aCertificateThatEndsWhileTheCredentialIsAskedKeepsTheAgentFromRunning(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState(CONTAINER));
        final Ports ports = ranAgain();
        ports.onServingAsked =
                () -> {
                    try {
                        org.fuin.porelo.app.model.TaskState.certifiedUntil(
                                state, java.time.Instant.parse("2026-01-02T03:04:05Z"));
                    } catch (final IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                };

        assertThat(bringWithRunEnded(context, request(dir).prompt("go on").build(), ports, true))
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.CERTIFICATION_REFUSED, null));
    }

    /** Harm: the last run's end and result are settled by a start that runs nothing. */
    @Test
    void aStoppedTaskWhoseCertificateEndedKeepsItsLastRunAsItWas(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Ports ports = ranAgain();
        runner.answering("ps", STOPPED);
        final Path state = lastRunUnsettled(context);
        org.fuin.porelo.app.model.TaskState.certifiedUntil(
                state, java.time.Instant.parse("2026-01-02T03:04:05Z"));
        final Map<String, String> before = files(dir.resolve("state"), dir.resolve("run"));

        assertThat(bring(context, request(dir).prompt("go on").build(), ports, false))
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.CERTIFICATION_REFUSED, null));
        assertThat(files(dir.resolve("state"), dir.resolve("run")))
                .as("every file of the task in %s", state)
                .isEqualTo(before);
    }

    /** Harm: a person is kept out of a task, or told to sign in for an agent that works. */
    @Test
    void onlyAStartThatRunsTheAgentByItselfIsAskedForItsCredential(@TempDir final Path dir)
            throws Exception {
        final Ports entered = ranAgain();
        entered.unattended = false;
        entered.serving = StartRefusal.SIGN_IN_NEEDED;
        assertThat(bring(context(dir), request(dir).build(), entered, true))
                .as("gone into")
                .isEqualTo(new BringBackOutcome.Running(CONTAINER, "p", 0, null));
        final Ports opened = ranAgain();
        opened.unattended = false;
        opened.opening = "hello";
        opened.serving = StartRefusal.SIGN_IN_NEEDED;
        assertThat(
                        bringWithRunEnded(
                                context(dir), request(dir).prompt("hello").build(), opened, true))
                .as("an attended start")
                .isEqualTo(new BringBackOutcome.Rerun(CONTAINER, "p"));
        final Ports working = ranAgain();
        working.serving = StartRefusal.SIGN_IN_NEEDED;
        assertThat(
                        bringWithRunEnded(
                                context(dir), request(dir).prompt("go on").build(), working, false))
                .as("an agent that works")
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.TASK_RUNNING, "RUNNING"));
        assertThat(entered.servingAsked + opened.servingAsked + working.servingAsked).isZero();
    }

    /** Harm: a run that ends between two looks starts an agent whose sign-in has ended. */
    @Test
    void aRunThatEndsDuringTheStartIsAskedForItsCredentialToo(@TempDir final Path dir)
            throws Exception {
        final Ports ports = ranAgain();
        ports.serving = StartRefusal.SIGN_IN_NEEDED;
        final PoreloContext context = context(dir);
        final Path state = lastRunUnsettled(context);
        final Map<String, String> before = files(dir.resolve("state"), dir.resolve("run"));
        final LaunchRequest request = request(dir).prompt("go on").build();
        ports.request = request;
        final java.util.Iterator<Boolean> looks = List.of(false, true).iterator();

        final BringBackOutcome outcome =
                new TaskBringBack(parts(), context, request, ports, any -> looks.next())
                        .bringBack(notices, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.SIGN_IN_NEEDED, null));
        assertThat(files(dir.resolve("state"), dir.resolve("run")))
                .as("every file of the task in %s", state)
                .isEqualTo(before);
        assertThat(ports.placesMoved).as("nor is its place written").isZero();
    }

    /** Harm: starts are held while a start waits for a sign-in, and its agent runs all the same. */
    @Test
    void aHoldSetWhileTheCredentialIsAskedKeepsTheAgentFromRunning(@TempDir final Path dir)
            throws Exception {
        final Ports ports = ranAgain();
        ports.onServingAsked = () -> ports.held = "starts are held";

        final BringBackOutcome outcome =
                bringWithRunEnded(context(dir), request(dir).prompt("go on").build(), ports, true);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.STARTS_HELD, "RUNNING"));
    }

    /** Ports of a start that runs the agent of a task that is up by itself. */
    private Ports ranAgain() {
        runner.answering("ps", UP);
        final Ports ports = new Ports();
        ports.unattended = true;
        ports.kept =
                new TaskProfile(
                        TaskProfile.VERSION,
                        "agent-a",
                        TaskMode.UNATTENDED,
                        null,
                        null,
                        "",
                        "deny",
                        null,
                        "provider-a",
                        null,
                        null,
                        0);
        return ports;
    }

    /** A last run whose client is gone, with the code it wrote: any settling changes files. */
    private static Path lastRunUnsettled(final PoreloContext context) throws IOException {
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState(CONTAINER));
        new TaskRunRecords(context)
                .started(CONTAINER, "p", null, Map.of(), "preview", null, "default");
        org.fuin.porelo.app.model.RunLimit.started(
                state,
                30,
                java.time.Instant.now().minusSeconds(60),
                new org.fuin.porelo.app.model.RunLimit.Waiter(Integer.MAX_VALUE, 1L),
                new org.fuin.porelo.app.model.RunLimit.Run("aaaa", MachineBoot.current(), true));
        Files.writeString(org.fuin.porelo.app.model.RunLimit.exitFile(state, "aaaa"), "0");
        return state;
    }

    /** Every file below some folders with its text. */
    private static Map<String, String> files(final Path... roots) throws IOException {
        final Map<String, String> all = new java.util.TreeMap<>();
        for (final Path root : roots) {
            if (!Files.exists(root)) {
                continue;
            }
            try (var found = Files.walk(root)) {
                for (final Path file : found.filter(Files::isRegularFile).toList()) {
                    all.put(file.toString(), Files.readString(file));
                }
            }
        }
        return all;
    }

    @Test
    void aRerunOfAnOpeningTextIsNotHeld(@TempDir final Path dir) throws Exception {
        final Ports ports = new Ports();
        ports.opening = "the first turn";
        runner.answering("ps", UP);

        final BringBackOutcome outcome =
                bringWithRunEnded(
                        context(dir),
                        request(dir).mode(TaskMode.AGENT).prompt("go on").build(),
                        ports,
                        true);

        assertThat(outcome).isEqualTo(new BringBackOutcome.Rerun(CONTAINER, "p"));
        assertThat(ports.released).as("the daemon refuses it unrun").isEqualTo(1);
    }

    @Test
    void aRerunWhileStartsAreHeldIsRefusedAsHeldAndStillAnsweredRunning(@TempDir final Path dir)
            throws Exception {
        final Ports ports = new Ports();
        ports.held = "starts are held";
        runner.answering("ps", UP);

        final BringBackOutcome outcome =
                bringWithRunEnded(context(dir), request(dir).prompt("go on").build(), ports, true);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.STARTS_HELD, "RUNNING"));
        assertThat(notices.lines).containsExactly("porelo: starts are held");
    }

    @Test
    void aSavedTaskWhoseTokensWereNotKeptPredatesTheRestart(@TempDir final Path dir)
            throws Exception {
        final Ports ports = new Ports();
        runner.answering("ps", STOPPED);
        final PoreloContext context = context(dir);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        List.of("porelo", "gate", "serve"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(Files.createDirectories(context.paths().tasks().taskRecord(CONTAINER)));

        final BringBackOutcome outcome = bring(context, request(dir).build(), ports, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.PredatesRestart(
                                CONTAINER, "p", 69, StartRefusal.TASK_PREDATES_RESTART));
        assertThat(((BringBackOutcome.Answered) outcome).action()).isEqualTo("PREDATES_RESTART");
        assertThat(notices.lines).isNotEmpty();
    }

    @Test
    void aSavedTaskWithNothingButItsRepositoriesAsksForALockedVault(@TempDir final Path dir)
            throws Exception {
        // Harm: a task the vault can bring back is said to predate the restart, and is given up.
        final Ports ports = new Ports();
        runner.answering("ps", STOPPED);
        final PoreloContext context = context(dir);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "repository",
                                        List.of("porelo", "vault", "repositories", "--port", "1"),
                                        Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(Files.createDirectories(context.paths().tasks().taskRecord(CONTAINER)));
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), "a-test-passphrase".toCharArray());

        assertThat(bring(context, request(dir).build(), ports, false))
                .isInstanceOf(BringBackOutcome.NeedsVault.class);
    }

    @Test
    void aResumeThatEndedAnswersTheWordOfItsOutcome() {
        assertThat(TaskBringBack.resumeAnswer("c", "p", 0, TaskControl.Outcome.RESUMED))
                .isEqualTo(new BringBackOutcome.Resume("c", "p", 0, null));
        assertThat(TaskBringBack.resumeAnswer("c", "p", 0, TaskControl.Outcome.NO_HELPERS_RECORDED))
                .isEqualTo(new BringBackOutcome.Resume("c", "p", 0, null));
        assertThat(TaskBringBack.resumeAnswer("c", "p", 70, TaskControl.Outcome.HELPERS_INCOMPLETE))
                .isEqualTo(new BringBackOutcome.Resume("c", "p", 70, StartRefusal.HELPERS_NOT_UP));
        assertThat(TaskBringBack.resumeAnswer("c", "p", 70, TaskControl.Outcome.NOT_TAKEN_BACK))
                .isEqualTo(new BringBackOutcome.Resume("c", "p", 70, StartRefusal.HELPERS_NOT_UP));
        assertThat(TaskBringBack.resumeAnswer("c", "p", 0, TaskControl.Outcome.ALREADY_RUNNING))
                .isEqualTo(new BringBackOutcome.Running("c", "p", 0, null));
    }

    @Test
    void anUnreachableRuntimeRefusesAsAnUnreadableRecord() {
        assertThat(TaskBringBack.resumeRefusal(TaskControl.Outcome.RUNTIME_UNREACHABLE))
                .isEqualTo(StartRefusal.RECORD_UNREADABLE);
        assertThat(
                        TaskBringBack.resumeAnswer(
                                "c", "p", 69, TaskControl.Outcome.RUNTIME_UNREACHABLE))
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                "c", "p", StartRefusal.RECORD_UNREADABLE, null));
    }

    @Test
    void aRuntimeThatCannotListItsTasksRefusesTheBringBackAsAnUnreadableRecord(
            @TempDir final Path dir) throws Exception {
        // Harm: the bring-back ended in an unexpected failure instead of saying that the runtime
        // could not be asked.
        final PoreloContext context = context(dir);
        final Ports ports = new Ports();
        ports.lists = context;
        runner.failing("ps", 125, "cannot connect to the runtime socket");

        final BringBackOutcome outcome = bring(context, request(dir).build(), ports, false);

        assertThat(outcome)
                .as("its container not known yet, the task is named as the request names it")
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                "work", "p", StartRefusal.RECORD_UNREADABLE, null));
        assertThat(((BringBackOutcome.Answered) outcome).code()).isEqualTo(69);
        assertThat(notices.lines)
                .singleElement()
                .asString()
                .contains(
                        "the container runtime could not be asked",
                        "cannot connect to the runtime socket");
        assertThat(ports.steps).isEmpty();
        assertThat(ports.informed).isEmpty();
        assertThat(ports.begun).isEmpty();
    }

    @Test
    void aRuntimeThatCannotBeAskedForTheContainerRefusesBeforeItIsEnrolledInformedOrBegun(
            @TempDir final Path dir) throws Exception {
        // Harm: a task the runtime could not be asked about was taken into its conversations,
        // its mailbox and guide written and its run begun, before its resume was refused.
        final PoreloContext context = context(dir);
        final Ports ports = new Ports();
        runner.answering("ps", STOPPED);
        runner.failing("{{.Id}}", 125, "cannot connect to the runtime socket");
        RunPlace.atPullRequest(
                        new org.fuin.porelo.gate.review.TaskParts(
                                org.fuin.porelo.gate.review.TaskParts.Workspace.OWN,
                                List.of(),
                                true,
                                java.util.Set.of(org.fuin.porelo.gate.review.Right.PUSH),
                                false),
                        "work",
                        "https://forge.example/acme/p/pull/7")
                .writeTo(
                        Files.createDirectories(context.paths().tasks().containerState(CONTAINER)));

        final BringBackOutcome outcome = bring(context, request(dir).build(), ports, false);

        assertThat(ports.steps)
                .as("nothing enrolled")
                .noneMatch(
                        step ->
                                step.step()
                                        == org.fuin.porelo.app.model.StartStep.Step.CONVERSATION);
        assertThat(ports.informed).isEmpty();
        assertThat(ports.begun).isEmpty();
        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.RECORD_UNREADABLE, null));
        assertThat(notices.lines)
                .singleElement()
                .asString()
                .contains(
                        "the container runtime could not be asked",
                        "cannot connect to the runtime socket");
        assertThat(runner.lines()).noneMatch(line -> line.contains(" start "));
    }

    @Test
    void aTaskRunAgainAtItsPlaceSaysHowManyHeldItemsLapseBeforeItsRunBegins(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final String place = "https://forge.example/acme/p/pull/7";
        runner.answering("ps", STOPPED);
        RunPlace.atPullRequest(
                        org.fuin.porelo.gate.review.TaskParts.anothersWork(java.util.Set.of()),
                        "work",
                        place)
                .writeTo(
                        Files.createDirectories(context.paths().tasks().containerState(CONTAINER)));
        final var holds =
                new org.fuin.porelo.gate.review.HoldJournal(context.paths().gate().reviewHolds());
        final String head = "a".repeat(40);
        holdAt(holds, CONTAINER, place, head, 3);
        holdAt(holds, "porelo-p-other", place, head, 1);
        final List<String> saidBefore = new ArrayList<>();
        final Ports ports = new Ports();
        ports.onBegin =
                () -> {
                    saidBefore.addAll(notices.lines);
                    holds.startRun(CONTAINER, place);
                };

        bring(context, request(dir).build(), ports, false);

        assertThat(ports.begun).containsExactly(CONTAINER);
        assertThat(saidBefore)
                .filteredOn(line -> line.contains("lapse"))
                .singleElement()
                .asString()
                .contains("3 held items of the earlier run lapse");
        assertThat(holds.count("porelo-p-other")).as("the other task's item stays").isOne();

        notices.lines.clear();
        bring(context, request(dir).build(), new Ports(), false);

        assertThat(notices.lines).noneMatch(line -> line.contains("lapse"));
    }

    private static void atPullRequest(final PoreloContext context, final String place)
            throws java.io.IOException {
        RunPlace.atPullRequest(
                        new org.fuin.porelo.gate.review.TaskParts(
                                org.fuin.porelo.gate.review.TaskParts.Workspace.OWN,
                                List.of(),
                                true,
                                java.util.Set.of(org.fuin.porelo.gate.review.Right.PUSH),
                                false),
                        "work",
                        place)
                .writeTo(
                        Files.createDirectories(context.paths().tasks().containerState(CONTAINER)));
    }

    private static void holdAt(
            final org.fuin.porelo.gate.review.HoldJournal holds,
            final String task,
            final String place,
            final String head,
            final int items) {
        final int number = holds.startRun(task, place);
        final var run =
                new org.fuin.porelo.gate.review.Run(
                        place,
                        new org.fuin.porelo.gate.review.Pinned(
                                new org.fuin.porelo.gate.review.Push(
                                        "p", "p", "work", head, null, "c0ffeec0ffee"),
                                null),
                        number);
        for (int item = 0; item < items; item++) {
            holds.hold(
                    run,
                    task,
                    org.fuin.porelo.gate.review.Direction.OUTGOING,
                    new org.fuin.porelo.gate.review.ForgeReply(
                            "t-" + item, new org.fuin.porelo.gate.review.Body("see")),
                    null,
                    null);
        }
    }

    @Test
    void aResumeThatNeedsTheVaultOrPredatesTheRestartAnswersItsOwnWord() {
        assertThat(TaskBringBack.resumeAnswer("c", "p", 69, TaskControl.Outcome.NEEDS_VAULT))
                .isEqualTo(
                        new BringBackOutcome.NeedsVault("c", "p", 69, StartRefusal.VAULT_LOCKED));
        assertThat(TaskBringBack.resumeAnswer("c", "p", 69, TaskControl.Outcome.PREDATES_RESTART))
                .isEqualTo(
                        new BringBackOutcome.PredatesRestart(
                                "c", "p", 69, StartRefusal.TASK_PREDATES_RESTART));
        assertThat(TaskBringBack.resumeAnswer("c", "p", 69, TaskControl.Outcome.TOKENS_NOT_KEPT))
                .isEqualTo(
                        new BringBackOutcome.PredatesRestart(
                                "c", "p", 69, StartRefusal.TASK_PREDATES_RESTART));
    }

    @Test
    void aResumeWhoseNetworkBlockWasNotShownIsRefusedForIt() {
        assertThat(TaskBringBack.resumeAnswer("c", "p", 69, TaskControl.Outcome.BLOCK_OPEN))
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                "c", "p", StartRefusal.NETWORK_BLOCK_OPEN, null));
        assertThat(TaskBringBack.resumeAnswer("c", "p", 69, TaskControl.Outcome.BLOCK_UNREADABLE))
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                "c", "p", StartRefusal.NETWORK_BLOCK_UNREADABLE, null));
    }

    @Test
    void aResumeWhoseLoadedRulesDifferIsRefusedForItWithItsOwnCode() {
        assertThat(
                        TaskBringBack.resumeAnswer(
                                "c", "p", 70, TaskControl.Outcome.EGRESS_RULES_DIFFER))
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                "c", "p", StartRefusal.EGRESS_RULES_DIFFER, null));
    }

    @Test
    void aResumeWithoutAWordAnswersItsRefusalOrNone() {
        assertThat(TaskBringBack.resumeAnswer("c", "p", 69, TaskControl.Outcome.NO_CONTAINER))
                .isEqualTo(
                        new BringBackOutcome.Refused("c", "p", StartRefusal.CONTAINER_GONE, null));
        assertThat(TaskBringBack.resumeAnswer("c", "p", 64, TaskControl.Outcome.NOT_A_TASK))
                .isEqualTo(new BringBackOutcome.Refused("c", "p", StartRefusal.WRONG_USE, null));
        assertThat(TaskBringBack.resumeAnswer("c", "p", 70, TaskControl.Outcome.STOPPED))
                .isEqualTo(new BringBackOutcome.NotResumed("c", "p", 70));
    }

    @Test
    void aResumeWhoseCodeIsNotItsReasonsExitCodeFailsLoudWhateverWordItTakes() {
        assertThatThrownBy(
                        () ->
                                TaskBringBack.resumeAnswer(
                                        "c", "p", 70, TaskControl.Outcome.NO_CONTAINER))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("an answer's code is its reason's exit code");
        assertThatThrownBy(
                        () ->
                                TaskBringBack.resumeAnswer(
                                        "c", "p", 70, TaskControl.Outcome.NEEDS_VAULT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("an answer's code is its reason's exit code");
        assertThatThrownBy(
                        () ->
                                TaskBringBack.resumeAnswer(
                                        "c", "p", 69, TaskControl.Outcome.HELPERS_INCOMPLETE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("an answer's code is its reason's exit code");
    }

    /** The record of a task whose start named a conversation, or none. */
    private static TaskProfile madeIn(
            final @org.jspecify.annotations.Nullable String conversation) {
        return new TaskProfile(
                TaskProfile.VERSION,
                "agent-a",
                TaskMode.AGENT,
                null,
                null,
                "2026-01-01T00:00:00Z",
                "deny",
                null,
                null,
                null,
                null,
                0,
                null,
                TaskProfile.FROM_AGENT,
                null,
                null,
                null,
                null,
                null,
                false,
                false,
                conversation);
    }

    // Harm: a caller believes the task talks in the conversation it named, and it talks in another.
    @Test
    void aTaskBroughtBackIntoAnotherConversationThanItsOwnIsRefusedAsKeptAsMade(
            @TempDir final Path dir) throws Exception {
        final Ports ports = new Ports();
        ports.kept = madeIn("plan-7");
        runner.answering("ps", STOPPED);

        final BringBackOutcome outcome =
                bring(context(dir), request(dir).conversation("plan-8").build(), ports, false);

        assertThat(outcome)
                .isEqualTo(
                        new BringBackOutcome.Refused(
                                CONTAINER, "p", StartRefusal.TASK_KEPT_AS_MADE, null));
        assertThat(notices.lines)
                .singleElement()
                .asString()
                .contains("was started in the conversation 'plan-7'");
    }

    @Test
    void aTaskMadeInNoConversationOrWithoutARecordIsRefusedWhenItsStartNamesOne(
            @TempDir final Path dir) throws Exception {
        runner.answering("ps", STOPPED);
        final List<TaskProfile> records = new ArrayList<>();
        records.add(madeIn(null));
        records.add(null);
        for (final TaskProfile record : records) {
            final Ports ports = new Ports();
            ports.kept = record;

            assertThat(
                            bring(
                                    context(dir),
                                    request(dir).conversation("plan-7").build(),
                                    ports,
                                    false))
                    .as("record %s", record)
                    .isEqualTo(
                            new BringBackOutcome.Refused(
                                    CONTAINER, "p", StartRefusal.TASK_KEPT_AS_MADE, null));
        }
        assertThat(notices.lines)
                .hasSize(2)
                .allSatisfy(line -> assertThat(line).contains("was started in no conversation"));
    }

    @Test
    void aTaskBroughtBackNamingItsOwnConversationOrNoneGoesOn(@TempDir final Path dir)
            throws Exception {
        runner.answering("ps", UP);
        for (final LaunchRequest request :
                List.of(request(dir).conversation("plan-7").build(), request(dir).build())) {
            final Ports ports = new Ports();
            ports.kept = madeIn("plan-7");

            assertThat(bring(context(dir), request, ports, true))
                    .as("conversation %s", request.conversation())
                    .isEqualTo(new BringBackOutcome.Running(CONTAINER, "p", 0, null));
        }
        assertThat(notices.lines).isEmpty();
    }

    /** Takes the lines a bring-back says. */
    private static final class Notices implements StartNotices {

        final List<String> lines = new ArrayList<>();

        @Override
        public void notice(final Notice notice) {
            if (!notice.text().equals("\n")) {
                lines.add(notice.text());
            }
        }

        @Override
        public void ended(final StartResult result) {}
    }

    /** What the launch keeps and answers while a task is brought back. */
    private static final class Ports implements BringBackPorts {

        @org.jspecify.annotations.Nullable LaunchRequest request;

        boolean certifiedAhead;

        /** The one task the start may bring back, or {@code null}. */
        @org.jspecify.annotations.Nullable CheckedTask again;

        /** What another start or removal does right before the name is reserved. */
        Runnable beforeReserved = () -> {};

        /** What the task's start recorded, or {@code null} for no record. */
        @org.jspecify.annotations.Nullable TaskProfile kept;

        boolean hooksReady = true;

        boolean unattended;
        boolean downOnSecondLook;
        @org.jspecify.annotations.Nullable StartsHolds holds;

        @org.jspecify.annotations.Nullable String held;

        /** What the holds answer from their second look on, or {@code null} for {@link #held}. */
        @org.jspecify.annotations.Nullable String heldFromSecondLook;

        int heldLooks;

        @org.jspecify.annotations.Nullable String opening;

        @org.jspecify.annotations.Nullable String broughtBackAt;

        TaskLaunch.@org.jspecify.annotations.Nullable PartsRefused partsRefused;

        @org.jspecify.annotations.Nullable StartRefusal credentials;

        TaskReservations.@org.jspecify.annotations.Nullable ContainerNameTaken taken;

        TaskReservations.@org.jspecify.annotations.Nullable ContainerNameTaken nameTaken;

        final List<String> reserved = new ArrayList<>();

        final List<TaskLaunch.@org.jspecify.annotations.Nullable CredentialRefusal>
                credentialRefusals = new ArrayList<>();

        int released;

        /** Whether the name is reserved, as a claim on the machine holds it against every start. */
        boolean nameHeld;

        /**
         * Where the launch's container is looked up, as the launch's own port lists the runtime's
         * tasks to name it, or {@code null} for a name given without asking.
         */
        @org.jspecify.annotations.Nullable PoreloContext lists;

        /** Every step the bring-back said. */
        final List<org.fuin.porelo.app.model.StartStep> steps = new ArrayList<>();

        /** The tasks its mailbox and guide were made ready for. */
        final List<String> informed = new ArrayList<>();

        /** The tasks whose run was begun at their place. */
        final List<String> begun = new ArrayList<>();

        /** What happens when a run begins. */
        Runnable onBegin = () -> {};

        int credentialsAsked;

        /** What the credential that serves a running task answers. */
        @org.jspecify.annotations.Nullable StartRefusal serving;

        int servingAsked;

        /** What happens while that credential is asked about. */
        Runnable onServingAsked = () -> {};

        int placesMoved;

        @Override
        public Supplier<InstalledAgents> installedAgents() {
            return () -> {
                throw new AssertionError("no agent is asked");
            };
        }

        @Override
        public StartSteps steps() {
            return new StartSteps(steps::add);
        }

        @Override
        public boolean certifiedAhead() {
            return certifiedAhead;
        }

        @Override
        public @org.jspecify.annotations.Nullable CheckedTask again() {
            return again;
        }

        @Override
        public void credentialRefusal(
                final TaskLaunch.@org.jspecify.annotations.Nullable CredentialRefusal refusal) {
            credentialRefusals.add(refusal);
        }

        @Override
        public void hostDirectoryRefused(
                final org.fuin.porelo.app.taskstate.HostDirectories.HostDirectoryRefused refusal) {
            throw new AssertionError("no task here has a directory of this host", refusal);
        }

        @Override
        public LaunchRequest adopt(final Project project, final StartNotices notices) {
            return java.util.Objects.requireNonNull(request);
        }

        @Override
        public String startContainer(final Project project) {
            final PoreloContext context = lists;
            if (context != null) {
                context.containers().poreloTasks();
            }
            return CONTAINER;
        }

        @Override
        public @org.jspecify.annotations.Nullable String opening() {
            return opening;
        }

        @Override
        public boolean continuesFromInbox(final String container) {
            return false;
        }

        @Override
        public boolean runsUnattended() {
            return unattended;
        }

        @Override
        public @org.jspecify.annotations.Nullable String held(final boolean unattendedStart) {
            heldLooks++;
            final StartsHolds current = holds;
            if (current != null) {
                final var standing = current.holds(unattendedStart);
                return standing.isEmpty() ? null : StartsHolds.said(standing);
            }
            if (!unattendedStart) return null;
            return heldLooks > 1 && heldFromSecondLook != null ? heldFromSecondLook : held;
        }

        @Override
        public void reserveTask(
                final Project project, final String container, final PrintWriter err) {
            beforeReserved.run();
            reserved.add(container);
            if (taken != null) {
                throw taken;
            }
            if (nameHeld) {
                throw new TaskReservations.ContainerNameTaken(
                        container, project.name(), "", project.name(), "itself");
            }
            nameHeld = true;
        }

        @Override
        public void startingBranch(final @org.jspecify.annotations.Nullable TaskBase base) {}

        @Override
        public @org.jspecify.annotations.Nullable String broughtBackAt(
                final String project, final String container) {
            return broughtBackAt;
        }

        @Override
        public TaskLaunch.@org.jspecify.annotations.Nullable PartsRefused partsRefused() {
            return partsRefused;
        }

        @Override
        public @org.jspecify.annotations.Nullable TaskProfile keptProfile(final String container) {
            return kept;
        }

        @Override
        public @org.jspecify.annotations.Nullable StartRefusal credentialsRefused(
                final Project project,
                final @org.jspecify.annotations.Nullable Repository worked,
                final @org.jspecify.annotations.Nullable TaskProfile profile,
                final String container,
                final LaunchReporter reporter) {
            credentialsAsked++;
            return credentials;
        }

        @Override
        public @org.jspecify.annotations.Nullable StartRefusal servingCredentialRefused(
                final TaskProfile profile, final String container, final LaunchReporter reporter) {
            servingAsked++;
            onServingAsked.run();
            return serving;
        }

        @Override
        public void placeMoved(final String container) {
            placesMoved++;
        }

        @Override
        public boolean hooksReady(final StartNotices notices) {
            final StartsHolds current = holds;
            if (downOnSecondLook && current != null) {
                try {
                    current.changeHost(java.util.Set.of(StartsHolds.DOWN), java.util.Set.of());
                } catch (IOException ex) {
                    throw new java.io.UncheckedIOException(ex);
                }
            }
            return hooksReady;
        }

        @Override
        public void settingsMovedOn(
                final Path projectFile,
                final String project,
                final Repository repository,
                final StartNotices notices) {}

        @Override
        public void informed(final Project project, final String container) {
            informed.add(container);
        }

        @Override
        public void beginRun(final String container, final RunPlace place) {
            begun.add(container);
            onBegin.run();
        }

        @Override
        public @org.jspecify.annotations.Nullable String unwatched() {
            return null;
        }

        @Override
        public @org.jspecify.annotations.Nullable String atPinnedHead(
                final String container, final RunPlace place) {
            return null;
        }

        @Override
        public PrintWriter reporting(final PrintWriter err) {
            return err;
        }

        @Override
        public void nameTaken(final TaskReservations.ContainerNameTaken taken) {
            this.nameTaken = taken;
        }

        @Override
        public StartRefusal reservationVaultRefusal() {
            return StartRefusal.VAULT_LOCKED;
        }

        @Override
        public void releaseReservation() {
            released++;
            nameHeld = false;
        }
    }
}
