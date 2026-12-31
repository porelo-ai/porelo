package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.ProcessStarts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A terminal opened while its task still starts. Harm: it ended with 70 and the advice to choose
 * another task name, for the very task the person had just started.
 */
class AttachDuringStartTest extends TaskRunCommandSupport {

    private static final String CONTAINER = "porelo-uc-shell";

    private static final String AWAITED = " is still being started";

    /** The start: a thread of its own, since a lease belongs to the thread that took it. */
    private final ExecutorService starter = Executors.newSingleThreadExecutor();

    /** The second terminal. */
    private final ExecutorService terminal = Executors.newSingleThreadExecutor();

    private TaskReservations.Lease lease;

    /** The program named in place of podman, which a machine of the support class sets. */
    private final String podman = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);

    @AfterEach
    void end() throws Exception {
        if (podman == null) {
            System.clearProperty(org.fuin.porelo.runtime.Podman.NAMED);
        } else {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman);
        }
        terminal.shutdownNow();
        starter.submit(
                        () -> {
                            if (lease != null) {
                                lease.close();
                            }
                            return null;
                        })
                .get(20, TimeUnit.SECONDS);
        starter.shutdownNow();
    }

    private PoreloContext agentTask(final Path dir) throws IOException {
        final PoreloContext context = endedRunContext(dir, true);
        recordSubagents(shellState(context), "preview", 0, org.fuin.porelo.wire.TaskMode.AGENT);
        existing(RUNNING_SHELL);
        runner.answering("{{.Id}}", "a1b2c3d4e5f6");
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        return context;
    }

    private void startBegins(final PoreloContext context, final String task, final String container)
            throws Exception {
        on(() -> lease = new TaskReservations(context).start("uc", task, container));
    }

    private void startLetsGo() throws Exception {
        on(
                () -> {
                    lease.close();
                    return lease = null;
                });
    }

    private <T> void on(final Callable<T> action) throws Exception {
        starter.submit(action).get(20, TimeUnit.SECONDS);
    }

    private Future<Integer> attach(final PoreloContext context, final String name) {
        return terminal.submit(() -> execute(context, "task", "attach", name));
    }

    /** Waits until the second terminal says that it waits, or ended without. */
    private void saysItWaits(final Future<Integer> attached) throws Exception {
        final long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!err.toString().contains(AWAITED)
                && !attached.isDone()
                && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(attached.isDone())
                .as(
                        "the terminal waits; ended with %s: %s",
                        attached.isDone() ? attached.get() : "-", err)
                .isFalse();
        assertThat(err.toString()).contains(AWAITED);
    }

    // Harm: the recorded fault itself.
    @Test
    void anAttachDuringAStartWaitsAndGoesInOnceTheStartLetGo(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = agentTask(dir);
        startBegins(context, "shell", CONTAINER);

        final Future<Integer> attached = attach(context, CONTAINER);
        saysItWaits(attached);
        assertThat(execCalls).as("nothing is done to the task meanwhile").isEmpty();
        startLetsGo();

        assertThat(attached.get(20, TimeUnit.SECONDS)).as("said: %s", err).isZero();
        assertThat(execCalls).as("the person is in").hasSize(1);
        assertThat(err.toString().lines().filter(line -> line.contains(AWAITED)))
                .as("the wait is said in one line")
                .hasSize(1);
        assertThat(err.toString()).doesNotContain("choose another task name");
    }

    // Harm: a person waits at a terminal for a start that failed, and is not told why.
    @Test
    void anAttachDuringARecordedStartThatFailsSaysItsStepAndCause(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = agentTask(dir);
        final java.util.concurrent.atomic.AtomicReference<StartUnderWay> start =
                new java.util.concurrent.atomic.AtomicReference<>();
        on(
                () -> {
                    start.set(
                            StartsUnderWay.of(context)
                                    .begin(
                                            new StartEntry.Described(
                                                    "uc", "fresh", "", "", "SHELL", "")));
                    start.get()
                            .step(
                                    new org.fuin.porelo.app.model.StartStep(
                                            org.fuin.porelo.app.model.StartStep.Step.IMAGE,
                                            org.fuin.porelo.app.model.StartStep.State.STARTED,
                                            "",
                                            "",
                                            ""));
                    return null;
                });

        final Future<Integer> attached = attach(context, "fresh");
        saysItWaits(attached);
        on(
                () -> {
                    start.get().failed("start_failed", 70, java.util.List.of("no space left"));
                    start.get().over();
                    return null;
                });

        assertThat(attached.get(20, TimeUnit.SECONDS)).isEqualTo(70);
        assertThat(err.toString()).contains("image", "no space left");
        assertThat(execCalls).isEmpty();
    }

    // Harm: a person is asked to start a task that another start is bringing back already.
    @Test
    void anAttachWaitsForABringBackThatHasNotClaimedItsNameYet(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = agentTask(dir);
        final java.util.concurrent.atomic.AtomicReference<StartUnderWay> start =
                new java.util.concurrent.atomic.AtomicReference<>();
        on(
                () -> {
                    start.set(
                            StartsUnderWay.of(context)
                                    .begin(
                                            new StartEntry.Described(
                                                    "uc", "shell", "", "", "SHELL", "")));
                    return null;
                });

        final Future<Integer> attached = attach(context, CONTAINER);
        saysItWaits(attached);
        on(() -> start.get().handedOver());

        assertThat(attached.get(20, TimeUnit.SECONDS)).as("said: %s", err).isZero();
        assertThat(execCalls).hasSize(1);
    }

    /** A claim of a name as a file holds it, by a process of the test's choosing. */
    private void claimed(
            final PoreloContext context,
            final String container,
            final String project,
            final String task,
            final long pid,
            final String started)
            throws IOException {
        final java.util.Map<String, Object> claim = new java.util.LinkedHashMap<>();
        claim.put("version", 1);
        claim.put("project", project);
        claim.put("task", task);
        claim.put("container", container);
        claim.put("attempt", "an-attempt");
        claim.put("stage", "RESERVED");
        claim.put("id", "");
        claim.put("pid", Long.toString(pid));
        claim.put("started", started);
        claim.put("begun", "a-start");
        final Path file = context.paths().tasks().identity(container);
        Files.createDirectories(file.getParent());
        Files.setPosixFilePermissions(
                file.getParent(), PosixFilePermissions.fromString("rwx------"));
        Files.writeString(file, Json.write(claim) + "\n");
    }

    // Harm: the window opens the terminal at once, and is told that there is no such task.
    @Test
    void aTaskWhoseContainerDoesNotExistYetIsAwaitedByEitherName(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = agentTask(dir);
        startBegins(context, "fresh", "porelo-uc-fresh");

        final Future<Integer> attached = attach(context, "fresh");
        saysItWaits(attached);
        TaskIdentityFixture.running(
                context.paths(), "porelo-uc-fresh", "uc", "fresh", "0123456789ab");
        existing(
                "porelo-uc-fresh\tUp 1 second\t1700000000\t0\tuc\tguarded\tuc\t\t"
                        + "0123456789ab\tfresh\n");
        startLetsGo();

        assertThat(attached.get(20, TimeUnit.SECONDS)).as("said: %s", err).isZero();
        assertThat(String.join(" ", execCalls.getFirst())).contains("porelo-uc-fresh");
    }

    // Harm: the person is asked to start the task whose start just failed, or waits for ever.
    @Test
    void aStartThatLeftNoTaskEndsTheWaitAndOffersNoSecondStart(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = agentTask(dir);
        startBegins(context, "fresh", "porelo-uc-fresh");

        final Future<Integer> attached = attach(context, "porelo-uc-fresh");
        saysItWaits(attached);
        startLetsGo();

        assertThat(attached.get(20, TimeUnit.SECONDS)).as("said: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .contains("the start of porelo-uc-fresh has ended and it is not running");
        assertThat(execCalls).isEmpty();
    }

    // Harm: a second start of the task begins beside the one that brings it back.
    @Test
    void aStoppedTaskThatIsBroughtBackIsAwaitedAndNotStartedASecondTime(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = agentTask(dir);
        existing(
                ((org.fuin.porelo.app.StoppingCommandRunner) runner)
                        .listedTasks()
                        .replace("Up 4 minutes", "Exited (0) 1 minute ago"));
        startBegins(context, "shell", CONTAINER);

        final Future<Integer> attached = attach(context, "shell");
        saysItWaits(attached);
        startLetsGo();

        assertThat(attached.get(20, TimeUnit.SECONDS)).as("said: %s", err).isEqualTo(69);
        assertThat(out.toString()).doesNotContain("Start it and attach?");
        assertThat(runner.lines()).noneMatch(line -> line.contains("podman start"));
        assertThat(execCalls).isEmpty();
    }

    // Harm: a terminal hangs for ever on a start that was killed.
    @Test
    void theWaitEndsWhenTheStartingProcessDies(@TempDir final Path dir) throws Exception {
        final PoreloContext context = agentTask(dir);
        final Process holder = new ProcessBuilder("sleep", "60").start();
        try {
            claimed(
                    context,
                    "porelo-uc-fresh",
                    "uc",
                    "fresh",
                    holder.pid(),
                    new ProcessStarts().of(holder.pid()));

            final Future<Integer> attached = attach(context, "porelo-uc-fresh");
            saysItWaits(attached);
            holder.destroyForcibly().waitFor();

            assertThat(attached.get(20, TimeUnit.SECONDS)).as("said: %s", err).isEqualTo(69);
            assertThat(err.toString()).contains("the process that ran it is gone");
        } finally {
            holder.destroyForcibly();
        }
    }

    // Harm: leaving the wait takes the start down, or hangs until it ends.
    @Test
    void anInterruptEndsTheWaitAtOnceAndLeavesTheStartAlone(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = agentTask(dir);
        startBegins(context, "shell", CONTAINER);

        final Future<Integer> attached = attach(context, CONTAINER);
        saysItWaits(attached);
        terminal.shutdownNow();

        assertThat(attached.get(20, TimeUnit.SECONDS)).isEqualTo(130);
        assertThat(new TaskReservations(context).startHold(CONTAINER))
                .as("the start still holds its name")
                .isPresent();
        on(
                () -> {
                    assertThat(lease.calledOff()).as("the start was not called off").isFalse();
                    return null;
                });
        assertThat(execCalls).isEmpty();
    }

    // Harm: a person waits for, and goes into, what belongs to another task.
    @Test
    void aNameAnotherTaskHoldsIsRefusedAndNotAwaited(@TempDir final Path dir) throws Exception {
        final PoreloContext context = agentTask(dir);
        claimed(
                context,
                CONTAINER,
                "other",
                "thing",
                ProcessHandle.current().pid(),
                new ProcessStarts().own());

        assertThat(attach(context, CONTAINER).get(20, TimeUnit.SECONDS)).isEqualTo(70);

        assertThat(err.toString())
                .contains("belongs to project other, task thing; choose another task name")
                .doesNotContain(AWAITED);
        assertThat(execCalls).isEmpty();
    }

    // Harm: a claim a dead start left keeps the person out of a task that runs.
    @Test
    void aNameNoLivingStartHoldsIsNotAwaited(@TempDir final Path dir) throws Exception {
        final PoreloContext context = agentTask(dir);
        startBegins(context, "shell", CONTAINER);
        startLetsGo();

        assertThat(attach(context, CONTAINER).get(20, TimeUnit.SECONDS))
                .as("said: %s", err)
                .isZero();

        assertThat(err.toString()).doesNotContain(AWAITED);
        assertThat(execCalls).hasSize(1);
    }

    // Harm: a start in another project keeps a person out of a task that has long been up.
    @Test
    void aStartOfATaskWithTheSameNameInAnotherProjectHoldsNobodyUp(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = agentTask(dir);
        claimed(
                context,
                "porelo-other-shell",
                "other",
                "shell",
                ProcessHandle.current().pid(),
                new ProcessStarts().own());

        assertThat(attach(context, "shell").get(20, TimeUnit.SECONDS)).as("said: %s", err).isZero();

        assertThat(err.toString()).doesNotContain(AWAITED);
        assertThat(String.join(" ", execCalls.getFirst())).contains(CONTAINER);
    }

    // Harm: the person lands in one of two tasks by chance.
    @Test
    void aNameStartsOfTwoProjectsHaveIsAskedForByContainer(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = agentTask(dir);
        for (final String project : java.util.List.of("one", "two")) {
            claimed(
                    context,
                    "porelo-" + project + "-fresh",
                    project,
                    "fresh",
                    ProcessHandle.current().pid(),
                    new ProcessStarts().own());
        }

        assertThat(attach(context, "fresh").get(20, TimeUnit.SECONDS)).isEqualTo(64);

        assertThat(err.toString())
                .contains("several tasks called fresh are being started", "one", "two")
                .doesNotContain(AWAITED);
    }

    // Harm: a start at a terminal that goes into a running task fails as the attach did.
    @Test
    void goingIntoARunningTaskFromAStartWaitsAsTheAttachDoes(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = agentTask(dir);
        startBegins(context, "shell", CONTAINER);

        final Future<Integer> entered =
                terminal.submit(
                        () ->
                                TaskAttachCommand.goInto(
                                        context,
                                        CONTAINER,
                                        "uc/shell",
                                        false,
                                        new java.io.PrintWriter(out),
                                        new java.io.PrintWriter(err)));
        saysItWaits(entered);
        startLetsGo();

        assertThat(entered.get(20, TimeUnit.SECONDS)).as("said: %s", err).isZero();
        assertThat(execCalls).as("the person is in").hasSize(1);
    }

    // Harm: a start that takes the name after the attach looked makes it end with 70 again.
    @Test
    void aStartThatTakesTheNameWhileTheAttachGoesInIsAwaited(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = agentTask(dir);
        final java.util.concurrent.atomic.AtomicBoolean begun =
                new java.util.concurrent.atomic.AtomicBoolean();
        beforeEachCommand =
                command -> {
                    // Asked for the agent's session, after every look for a start before it.
                    if (command.describe().contains("has-session")
                            && begun.compareAndSet(false, true)) {
                        try {
                            startBegins(context, "shell", CONTAINER);
                        } catch (final Exception ex) {
                            throw new IllegalStateException(ex);
                        }
                    }
                };

        final Future<Integer> attached = attach(context, CONTAINER);
        saysItWaits(attached);
        startLetsGo();

        assertThat(begun).as("the start began in between").isTrue();
        assertThat(attached.get(20, TimeUnit.SECONDS)).as("said: %s", err).isZero();
        assertThat(execCalls).hasSize(1);
        assertThat(err.toString()).doesNotContain("choose another task name");
    }
}
