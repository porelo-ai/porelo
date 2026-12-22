package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.HelperStandIn;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.TaskProcessFixture;
import org.fuin.porelo.app.kernel.PoreloBinary;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.ClearanceWiring;
import org.fuin.porelo.app.task.RunningClearance;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.container.TaskPid;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.Sidecar;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Tests for changing enforcement on a task that is already running.
 *
 * <p>The state used to be chosen when a task started and never again, so what is asserted here is
 * mostly what must <em>not</em> happen: a change recorded for a task that is not running, a watcher
 * left behind when enforcement is turned off, and a resume that would bring back the mode somebody
 * just changed away from.
 */
@org.junit.jupiter.api.extension.ExtendWith(OwnPorelo.class)
class RunningClearanceTest {

    /** Who changes the mode. */
    private static final org.fuin.porelo.contracts.http.Caller.Owner OWNER =
            new org.fuin.porelo.contracts.http.Caller.Owner("person");

    private final FakeCommandRunner runner =
            new FakeCommandRunner() {
                @Override
                public synchronized CommandResult run(Command command) {
                    final CommandResult result = super.run(command);
                    if ("kill".equals(command.arguments().getFirst())) {
                        ProcessHandle.of(Long.parseLong(command.arguments().get(1)))
                                .ifPresent(ProcessHandle::destroy);
                    }
                    return result;
                }
            };

    private final StringWriter out = new StringWriter();

    private static final String CONTAINER = "porelo-demo-shell-1";

    private PoreloContext context(Path dir) {
        return context(dir, runner);
    }

    private PoreloContext context(Path dir, FakeCommandRunner commands) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(commands, new PoreloPaths(xdg, dir.resolve("bin")), command -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                .withLimits(LimitFactors.parse("machines=0.1,polling=0.1"));
    }

    /** A task that exists, with a profile and a sidecar, as a started one has. */
    private Path task(Path dir, String clearance) throws Exception {
        final PoreloContext context = context(dir);
        final Path state = context.paths().tasks().containerState(CONTAINER);
        Files.createDirectories(state);
        Sidecar.recordId(state, "a".repeat(64));
        new TaskProfile(
                        1,
                        "agent-a",
                        TaskMode.SHELL,
                        null,
                        null,
                        java.time.Instant.now().toString(),
                        clearance)
                .writeTo(state);
        new Sidecar(
                        Sidecar.VERSION,
                        "demo",
                        "guarded",
                        state.resolve("ruleset.nft").toString(),
                        state.resolve("dns.conf").toString(),
                        "/usr/bin/porelo",
                        state.toString())
                .writeTo(state.resolve("sidecar.json"));
        return state;
    }

    private RunningClearance.Result set(Path dir, String mode, boolean dryRun) {
        return RunningClearance.set(
                context(dir), CONTAINER, mode, dryRun, new PrintWriter(out, true), OWNER);
    }

    private RunningClearance.Result set(PoreloContext context, String mode) {
        return RunningClearance.set(
                context, CONTAINER, mode, false, new PrintWriter(out, true), OWNER);
    }

    /** The machine with a task process that stays the task's, so a watcher may enter it. */
    private PoreloContext running(Path dir) {
        return new TaskProcessFixture(
                        new TaskPid(123, java.time.Instant.EPOCH.plusNanos(123456789)), () -> true)
                .on(context(dir));
    }

    /** A resume and an event already present, so a failed change must preserve their contents. */
    private static void recorded(PoreloContext context, Path state) throws Exception {
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "watcher",
                                        ClearanceWiring.watcherCommand(
                                                context,
                                                "demo",
                                                "shell-1",
                                                new TaskProcessFixture(
                                                                new TaskPid(
                                                                        123,
                                                                        java.time.Instant.EPOCH),
                                                                () -> true)
                                                        .entry(),
                                                CONTAINER,
                                                "prompt"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);
        EventLog.record(context, EventLog.CLEARANCE, "demo", CONTAINER, "initial mode", OWNER);
    }

    private static List<String> records(PoreloContext context, Path state) throws Exception {
        return List.of(
                Files.readString(state.resolve(TaskProfile.FILE)),
                Files.readString(state.resolve(TaskHelpers.FILE)),
                Files.readString(context.paths().eventLog()));
    }

    /** A sleep-based watcher that records its mode as well as the usual helper identity. */
    private static Path watcher(Path directory, boolean listens, boolean recordsItsPid)
            throws Exception {
        return watcher(directory, listens, recordsItsPid, "");
    }

    /** The same watcher, which ends at once, never listening, in the one mode given. */
    private static Path watcher(
            Path directory, boolean listens, boolean recordsItsPid, String failsIn)
            throws Exception {
        Files.createDirectories(directory);
        final Path program = directory.resolve("porelo");
        Files.writeString(
                program,
                """
                #!/bin/sh
                directory=$(dirname "$0")
                mode=prompt
                for argument; do
                  [ "$argument" = --allow-all ] && mode=allow
                  [ "$argument" = --deny-all ] && mode=deny
                done
                printf '%s' "$mode" > "$directory/mode-$$"
                """
                        + (failsIn.isEmpty() ? "" : "[ \"$mode\" = " + failsIn + " ] && exit 1\n")
                        + (listens
                                ? OwnPorelo.watcher(
                                        HelperStandIn.registry(directory), recordsItsPid)
                                : HelperStandIn.lines(
                                        HelperStandIn.registry(directory), recordsItsPid)));
        Files.setPosixFilePermissions(
                program, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return program;
    }

    private static List<ProcessHandle> runningWatchers(Path directory) throws Exception {
        try (var files = Files.list(HelperStandIn.registry(directory))) {
            return files.map(HelperPid::verified)
                    .flatMap(java.util.Optional::stream)
                    .filter(ProcessHandle::isAlive)
                    .toList();
        }
    }

    @Test
    void aWatcherThatIgnoresItsSignalIsKilledAfterTheGrace(@TempDir Path dir) throws Exception {
        final Path state = task(dir, "prompt");
        // This runner acknowledges kill without ending the process, and the process ignores the
        // signal besides: only the kill after the grace ends it.
        final FakeCommandRunner commands = new FakeCommandRunner();
        commands.answering("{{.State.Pid}}", "123 a1b2c3d4e5f6");
        final PoreloContext context = context(dir, commands);
        recorded(context, state);
        final Process old = new ProcessBuilder("sh", "-c", "trap '' TERM; exec sleep 120").start();
        try {
            // Signalled only once it ignores the signal: until the trap ran, it would end by it.
            final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!old.toHandle().info().command().orElse("").endsWith("sleep")
                    && System.nanoTime() < until) {
                Thread.sleep(10);
            }
            HelperPid.record(state.resolve("watcher.pid"), old.toHandle());

            final var result =
                    RunningClearance.set(
                            context, CONTAINER, "off", false, new PrintWriter(out, true), OWNER);

            assertThat(result.outcome())
                    .as(result.detail())
                    .isEqualTo(RunningClearance.Outcome.CHANGED);
            assertThat(old.isAlive()).as("killed once the grace ran out").isFalse();
            assertThat(state.resolve("watcher.pid")).doesNotExist();
            assertThat(java.util.Objects.requireNonNull(TaskProfile.readFrom(state)).clearance())
                    .isEqualTo("off");
        } finally {
            old.destroyForcibly().waitFor();
        }
    }

    @Test
    void aFailedChangeStartsTheOldModeAgainSoARetryOfItFindsItsWatcher(@TempDir Path dir)
            throws Exception {
        final Path state = task(dir, "prompt");
        final PoreloContext context = running(dir);
        runner.answering("{{.State.Pid}}", "123 a1b2c3d4e5f6");
        recorded(context, state);
        final List<String> before = records(context, state);
        final Path directory = dir.resolve("helpers");
        final String own = System.getProperty(PoreloBinary.NAMED);
        // A watcher in allow mode never comes up; one in prompt mode does.
        System.setProperty(PoreloBinary.NAMED, watcher(directory, true, true, "allow").toString());
        try {
            final var failed = set(context, "allow");

            assertThat(failed.outcome()).isEqualTo(RunningClearance.Outcome.FAILED);
            assertThat(failed.detail())
                    .contains("watcher did not come up")
                    .contains("runs in prompt mode again");
            assertThat(records(context, state)).isEqualTo(before);

            assertThat(set(context, "prompt").outcome())
                    .isEqualTo(RunningClearance.Outcome.UNCHANGED);
            final var live = runningWatchers(directory);
            assertThat(live).as("the old mode's watcher runs again").hasSize(1);
            assertThat(HelperPid.verified(state.resolve("watcher.pid"))).contains(live.getFirst());
            assertThat(Files.readString(directory.resolve("mode-" + live.getFirst().pid())))
                    .isEqualTo("prompt");
        } finally {
            System.setProperty(PoreloBinary.NAMED, own);
            HelperStandIn.stop(directory);
        }
    }

    @Test
    void aTaskRemovedWhileAChangeWaitsForItsLockIsNotMadeAgain(@TempDir Path dir) throws Exception {
        final Path state = task(dir, "prompt");
        runner.answering("{{.State.Pid}}", "123 a1b2c3d4e5f6");
        final CountDownLatch started = new CountDownLatch(1);
        try (var threads = Executors.newSingleThreadExecutor()) {
            final var pending =
                    FileLocks.holding(
                            state.resolve("clearance.lock"),
                            () -> {
                                final var change =
                                        threads.submit(
                                                () -> {
                                                    started.countDown();
                                                    return set(dir, "off", false);
                                                });
                                try {
                                    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                    throw new java.io.IOException(
                                            "the waiting change was interrupted", ex);
                                }
                                assertThatThrownBy(() -> change.get(100, TimeUnit.MILLISECONDS))
                                        .isInstanceOf(java.util.concurrent.TimeoutException.class);
                                // Removed while the change waits, as a task's removal does.
                                try (var files = Files.walk(state)) {
                                    for (final Path each :
                                            files.sorted(java.util.Comparator.reverseOrder())
                                                    .toList()) {
                                        Files.delete(each);
                                    }
                                }
                                return change;
                            });

            assertThat(pending.get(15, TimeUnit.SECONDS).outcome())
                    .isEqualTo(RunningClearance.Outcome.NO_SUCH_TASK);
            assertThat(state).as("the removed task is not made again").doesNotExist();
        }
    }

    @ParameterizedTest(name = "listens={0}, recordsItsPid={1}")
    @CsvSource({"false, true", "true, false"})
    void aWatcherThatDoesNotComeUpRecordsNothingAndIsEnded(
            boolean listens, boolean recordsItsPid, @TempDir Path dir) throws Exception {
        final Path state = task(dir, "prompt");
        final PoreloContext context = running(dir);
        runner.answering("{{.State.Pid}}", "123 a1b2c3d4e5f6");
        recorded(context, state);
        final List<String> before = records(context, state);
        // Neither a socket nor a pid file left by an earlier watcher proves the new one came up.
        Files.createFile(state.resolve("clearance.sock"));
        Files.writeString(state.resolve("watcher.pid"), "not a process identity");
        final Path directory = dir.resolve("helpers");
        final String own = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(
                PoreloBinary.NAMED, watcher(directory, listens, recordsItsPid).toString());
        try {
            final var result = set(context, "allow");

            assertThat(result.outcome()).isEqualTo(RunningClearance.Outcome.FAILED);
            assertThat(result.detail())
                    .contains("watcher did not come up")
                    .as("the old mode's watcher is tried again, and fails the same way here")
                    .contains("no watcher could be started in prompt mode again");
            assertThat(records(context, state)).isEqualTo(before);
            assertThat(HelperStandIn.started(directory)).isEqualTo(2);
            assertThat(runningWatchers(directory)).isEmpty();
        } finally {
            System.setProperty(PoreloBinary.NAMED, own);
            HelperStandIn.stop(directory);
        }
    }

    @Test
    void racingChangesLeaveOneWatcherInTheRecordedMode(@TempDir Path dir) throws Exception {
        runner.answering("{{.State.Pid}}", "123 a1b2c3d4e5f6");
        final String own = System.getProperty(PoreloBinary.NAMED);
        try {
            for (int attempt = 0; attempt < 20; attempt++) {
                final Path iteration = dir.resolve("attempt-" + attempt);
                final Path state = task(iteration, "prompt");
                final Path directory = iteration.resolve("helpers");
                System.setProperty(PoreloBinary.NAMED, watcher(directory, true, true).toString());
                final PoreloContext context = running(iteration);
                final CountDownLatch ready = new CountDownLatch(2);
                final CountDownLatch start = new CountDownLatch(1);
                try (var threads = Executors.newFixedThreadPool(2)) {
                    final var allow =
                            threads.submit(() -> changeTogether(context, "allow", ready, start));
                    final var deny =
                            threads.submit(() -> changeTogether(context, "deny", ready, start));
                    assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                    start.countDown();
                    final var allowed = allow.get(15, TimeUnit.SECONDS);
                    final var denied = deny.get(15, TimeUnit.SECONDS);

                    assertThat(allowed.outcome()).isEqualTo(RunningClearance.Outcome.CHANGED);
                    assertThat(denied.outcome()).isEqualTo(RunningClearance.Outcome.CHANGED);
                    final String last;
                    if ("prompt".equals(allowed.was())) {
                        assertThat(denied.was()).isEqualTo("allow");
                        last = "deny";
                    } else {
                        assertThat(denied.was()).isEqualTo("prompt");
                        assertThat(allowed.was()).isEqualTo("deny");
                        last = "allow";
                    }
                    final var live = runningWatchers(directory);
                    assertThat(live).as("attempt %s leaves one watcher", attempt).hasSize(1);
                    final ProcessHandle survivor = live.getFirst();
                    assertThat(HelperPid.verified(state.resolve("watcher.pid"))).contains(survivor);
                    assertThat(Files.readString(directory.resolve("mode-" + survivor.pid())))
                            .isEqualTo(last);
                    assertThat(
                                    java.util.Objects.requireNonNull(TaskProfile.readFrom(state))
                                            .clearance())
                            .isEqualTo(last);
                    assertThat(TaskHelpers.readFrom(state).helpers())
                            .singleElement()
                            .satisfies(
                                    helper ->
                                            assertThat(helper.command())
                                                    .contains("--" + last + "-all"));
                    assertThat(HelperStandIn.started(directory)).isEqualTo(2);
                } finally {
                    start.countDown();
                    HelperStandIn.stop(directory);
                }
            }
        } finally {
            System.setProperty(PoreloBinary.NAMED, own);
        }
    }

    private static RunningClearance.Result changeTogether(
            PoreloContext context, String mode, CountDownLatch ready, CountDownLatch start)
            throws InterruptedException {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("the concurrent changes were not released");
        }
        return RunningClearance.set(
                context, CONTAINER, mode, false, new PrintWriter(new StringWriter()), OWNER);
    }

    @Test
    void aChangeWaitsForTheTaskLockAndReadsTheModeAgain(@TempDir Path dir) throws Exception {
        final Path state = task(dir, "prompt");
        runner.answering("{{.State.Pid}}", "123 a1b2c3d4e5f6");
        final CountDownLatch started = new CountDownLatch(1);
        try (var threads = Executors.newSingleThreadExecutor()) {
            final var pending =
                    FileLocks.holding(
                            state.resolve("clearance.lock"),
                            () -> {
                                final var change =
                                        threads.submit(
                                                () -> {
                                                    started.countDown();
                                                    return set(dir, "allow", false);
                                                });
                                try {
                                    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                    throw new java.io.IOException(
                                            "the waiting change was interrupted", ex);
                                }
                                assertThatThrownBy(() -> change.get(100, TimeUnit.MILLISECONDS))
                                        .isInstanceOf(java.util.concurrent.TimeoutException.class);
                                java.util.Objects.requireNonNull(TaskProfile.readFrom(state))
                                        .withClearance("allow")
                                        .writeTo(state);
                                return change;
                            });

            assertThat(pending.get(15, TimeUnit.SECONDS).outcome())
                    .isEqualTo(RunningClearance.Outcome.UNCHANGED);
            assertThat(state.resolve("clearance.log")).doesNotExist();
            assertThat(context(dir).paths().eventLog()).doesNotExist();
        }
    }

    @Test
    void aChangeWaitsForAResumeOfTheTask(@TempDir Path dir) throws Exception {
        final Path state = task(dir, "prompt");
        runner.answering("{{.State.Pid}}", "123 a1b2c3d4e5f6");
        final String before = Files.readString(state.resolve(TaskProfile.FILE));
        final CountDownLatch started = new CountDownLatch(1);
        try (var threads = Executors.newSingleThreadExecutor()) {
            // Held as a resume holds it, while it restarts the watcher from its record.
            final var pending =
                    FileLocks.holding(
                            state.resolveSibling(CONTAINER + ".resume.lock"),
                            () -> {
                                final var change =
                                        threads.submit(
                                                () -> {
                                                    started.countDown();
                                                    return set(dir, "off", false);
                                                });
                                try {
                                    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                    throw new java.io.IOException(
                                            "the waiting change was interrupted", ex);
                                }
                                assertThatThrownBy(() -> change.get(200, TimeUnit.MILLISECONDS))
                                        .as("a change waits while a resume holds its lock")
                                        .isInstanceOf(java.util.concurrent.TimeoutException.class);
                                assertThat(Files.readString(state.resolve(TaskProfile.FILE)))
                                        .as("nothing recorded while the resume runs")
                                        .isEqualTo(before);
                                return change;
                            });

            assertThat(pending.get(15, TimeUnit.SECONDS).outcome())
                    .isEqualTo(RunningClearance.Outcome.CHANGED);
            assertThat(java.util.Objects.requireNonNull(TaskProfile.readFrom(state)).clearance())
                    .isEqualTo("off");
        }
    }

    @Test
    void aWatcherNeverStartsForAReusedPid(@TempDir Path dir) throws Exception {
        final Path state = task(dir, "allow");
        final TaskPid process = new TaskPid(123, java.time.Instant.EPOCH.plusNanos(123456789));
        final var processes = new TaskProcessFixture(process, () -> false);
        final var context = processes.on(context(dir));
        runner.answering("{{.State.Pid}}", "123 a1b2c3d4e5f6");

        final var result =
                RunningClearance.set(
                        context, CONTAINER, "deny", false, new PrintWriter(out, true), OWNER);

        assertThat(result.outcome()).isEqualTo(RunningClearance.Outcome.NOT_RUNNING);
        assertThat(result.detail()).contains("no longer");
        assertThat(processes.calls).containsExactly("markOf " + CONTAINER, "ask");
        assertThat(TaskHelpers.readFrom(state).helpers()).isEmpty();
        assertThat(TaskProfile.readFrom(state).clearance()).isEqualTo("allow");
        assertThat(state.resolve("watcher.pid")).doesNotExist();
    }

    @Test
    void aRuntimeThatCannotBeAskedFailsTheChangeRatherThanCallTheTaskStopped(@TempDir Path dir)
            throws Exception {
        final Path state = task(dir, "allow");
        runner.failing("{{.State.Pid}}", 125, "Error: the runtime does not answer");

        final var result = set(dir, "deny", false);

        assertThat(result.outcome()).isEqualTo(RunningClearance.Outcome.FAILED);
        assertThat(result.detail())
                .contains("could not be asked of the runtime")
                .doesNotContain("reports no process");
        assertThat(TaskProfile.readFrom(state).clearance()).isEqualTo("allow");
        assertThat(state.resolve("watcher.pid")).doesNotExist();
    }

    @Test
    void aRuntimeWithoutTheProcessRoleRefusesAWatcherBeforeAnythingChanges(@TempDir Path dir)
            throws Exception {
        final Path state = task(dir, "allow");
        final org.fuin.porelo.runtime.recording.LackingRuntime lacking =
                org.fuin.porelo.runtime.recording.LackingRuntime.withoutProcesses();
        final PoreloContext context = context(dir).withRuntimes(settings -> lacking);
        recorded(context, state);
        final List<String> before = records(context, state);
        final int ran = runner.invocations().size();
        final Process watcher = new ProcessBuilder("sleep", "120").start();
        try {
            HelperPid.record(state.resolve("watcher.pid"), watcher.toHandle());

            final RunningClearance.Result result = set(context, "deny");

            assertThat(result.outcome()).isEqualTo(RunningClearance.Outcome.FAILED);
            assertThat(result.detail())
                    .isEqualTo(
                            "a clearance watcher needs the container runtime's process role,"
                                    + " which this machine's runtime does not have: its tasks do"
                                    + " not run as processes of this machine");
            assertThat(records(context, state))
                    .as("profile, helpers and event log as they were")
                    .isEqualTo(before);
            assertThat(watcher.isAlive()).as("the watcher was not stopped").isTrue();
            assertThat(state.resolve("watcher.pid")).as("its record is kept").exists();
            assertThat(runner.invocations().subList(ran, runner.invocations().size()))
                    .as("nothing signalled or run")
                    .isEmpty();
            assertThat(lacking.state().asked).as("nothing asked of the runtime").isEmpty();
            assertThat(state.resolve("clearance.lock")).as("no lock taken").doesNotExist();
            assertThat(state.resolveSibling(CONTAINER + ".resume.lock"))
                    .as("no resume lock taken")
                    .doesNotExist();
        } finally {
            watcher.destroyForcibly().waitFor();
        }
    }

    @Test
    void aRuntimeWithoutTheProcessRoleStillTurnsAWatcherOff(@TempDir Path dir) throws Exception {
        // Harm: turning a watcher off enters nothing of the task, yet a runtime without the
        // process role would keep it running in the mode somebody turned off.
        final Path state = task(dir, "prompt");
        final org.fuin.porelo.runtime.recording.LackingRuntime lacking =
                org.fuin.porelo.runtime.recording.LackingRuntime.withoutProcesses();
        final PoreloContext context = context(dir).withRuntimes(settings -> lacking);
        final Process watcher = new ProcessBuilder("sleep", "120").start();
        try {
            HelperPid.record(state.resolve("watcher.pid"), watcher.toHandle());
            new TaskHelpers(
                            List.of(
                                    new TaskHelpers.Helper(
                                            "watcher",
                                            List.of("porelo", "shield", "watch"),
                                            Map.of(),
                                            TaskHelpers.AFTER)))
                    .writeTo(state);

            final RunningClearance.Result result = set(context, "off");

            assertThat(result.outcome())
                    .as(result.detail())
                    .isEqualTo(RunningClearance.Outcome.CHANGED);
            assertThat(TaskProfile.readFrom(state).clearance()).isEqualTo("off");
            assertThat(TaskHelpers.readFrom(state).helpers()).as("not brought back").isEmpty();
            assertThat(watcher.isAlive()).as("the watcher was stopped").isFalse();
            assertThat(state.resolve("watcher.pid")).doesNotExist();
        } finally {
            watcher.destroyForcibly().waitFor();
        }
    }

    @Test
    void aModeNobodyKnowsIsRefusedAndNamesTheOnesThatExist(@TempDir Path dir) throws Exception {

        task(dir, "prompt");

        final RunningClearance.Result result = set(dir, "quiet", false);

        assertThat(result.outcome()).isEqualTo(RunningClearance.Outcome.UNKNOWN_MODE);
        assertThat(result.detail()).contains("prompt").contains("off");
    }

    @Test
    void changingToTheModeItIsAlreadyInRestartsNothing(@TempDir Path dir) throws Exception {

        // Restarting a watcher to arrive at the mode it was already in would put a gap in
        // enforcement for no reason at all.
        task(dir, "prompt");

        assertThat(set(dir, "prompt", false).outcome())
                .isEqualTo(RunningClearance.Outcome.UNCHANGED);
    }

    @Test
    void turningItOffStopsTheWatcherAndTakesItOutOfWhatAResumeWouldRestart(@TempDir Path dir)
            throws Exception {

        // The second half is the one that would have been missed: a resume rebuilds helpers from
        // resume.json, so leaving the watcher there would bring back the mode somebody just turned
        // off - silently, and only after a restart.
        final Path state = task(dir, "prompt");
        // A real process, recorded as a helper records itself: a bare id is no longer enough to be
        // signalled, because an id on its own names whatever holds it now.
        final Process watcher = new ProcessBuilder("sleep", "120").start();
        try {
            org.fuin.porelo.wire.HelperPid.record(state.resolve("watcher.pid"), watcher.toHandle());
            new TaskHelpers(
                            java.util.List.of(
                                    new TaskHelpers.Helper(
                                            "watcher",
                                            java.util.List.of("porelo", "shield", "watch"),
                                            java.util.Map.of(),
                                            TaskHelpers.AFTER)))
                    .writeTo(state);

            final RunningClearance.Result result = set(dir, "off", false);

            assertThat(result.outcome()).isEqualTo(RunningClearance.Outcome.CHANGED);
            assertThat(result.was()).isEqualTo("prompt");
            assertThat(java.nio.file.Files.readString(context(dir).paths().eventLog()))
                    .as("a change of what the task may reach is in the account's event log")
                    .contains("\"kind\":\"clearance\"")
                    .contains("mode prompt to off")
                    .as("named as the change of whoever made it")
                    .contains("\"by\":\"person\"");
            assertThat(runner.invocations())
                    .anySatisfy(
                            command ->
                                    assertThat(command.arguments())
                                            .containsExactly(
                                                    "kill", String.valueOf(watcher.pid())));
            assertThat(TaskHelpers.readFrom(state).helpers()).isEmpty();
            assertThat(TaskProfile.readFrom(state).clearance()).isEqualTo("off");
            assertThat(watcher.isAlive())
                    .as("a signalled watcher has ended before success")
                    .isFalse();
            assertThat(state.resolve("watcher.pid")).doesNotExist();
        } finally {
            watcher.destroyForcibly().waitFor();
        }
    }

    @Test
    void aPreviewChangesNothingAtAll(@TempDir Path dir) throws Exception {

        final Path state = task(dir, "prompt");
        // A real process, recorded as a helper records itself: a bare id is no longer enough to be
        // signalled, because an id on its own names whatever holds it now.
        final Process watcher = new ProcessBuilder("sleep", "120").start();
        try {
            org.fuin.porelo.wire.HelperPid.record(state.resolve("watcher.pid"), watcher.toHandle());

            final RunningClearance.Result result = set(dir, "off", true);

            assertThat(result.outcome()).isEqualTo(RunningClearance.Outcome.PREVIEWED);
            assertThat(state.resolve("watcher.pid")).exists();
            assertThat(state.resolve("clearance.lock")).doesNotExist();
            assertThat(TaskProfile.readFrom(state).clearance()).isEqualTo("prompt");
            assertThat(runner.invocations())
                    .noneSatisfy(command -> assertThat(command.arguments()).contains("kill"));
        } finally {
            watcher.destroyForcibly().waitFor();
        }
    }

    @Test
    void aTaskNothingKnowsIsRefusedRatherThanCreated(@TempDir Path dir) {

        assertThat(set(dir, "off", false).outcome())
                .isEqualTo(RunningClearance.Outcome.NO_SUCH_TASK);
    }

    @Test
    void aTaskStartedByAPoreloThatRecordedNoProfileSaysSo(@TempDir Path dir) throws Exception {

        // Changing it without a profile would mean inventing the rest of one, which would claim a
        // mode and a start time nobody recorded.
        Files.createDirectories(context(dir).paths().tasks().containerState(CONTAINER));

        assertThat(set(dir, "off", false).outcome())
                .isEqualTo(RunningClearance.Outcome.NOT_RECORDED);
    }

    @Test
    void theWatcherIsToldWhereTheTaskReachesTheHost(@TempDir Path dir) throws Exception {

        // It never asks about that address: an allow there would open every port of the host.
        final Path state = task(dir, "prompt");
        Files.writeString(state.resolve(TaskRunner.HOST_ADDRESS_FILE), "192.0.2.5");

        assertThat(
                        ClearanceWiring.watcherCommand(
                                context(dir),
                                "demo",
                                "shell",
                                new TaskProcessFixture(
                                                new TaskPid(42, java.time.Instant.EPOCH),
                                                () -> true)
                                        .entry(),
                                CONTAINER,
                                "deny"))
                .as("the watcher is started knowing the host")
                .containsSequence("--host-address", "192.0.2.5");
    }

    @Test
    void aWatcherKeepsTheWholeVerifiedTaskName(@TempDir Path dir) throws Exception {
        // Numeric suffixes belong to the task; dropping one directs its prompts elsewhere.
        final TaskPid process = new TaskPid(123, java.time.Instant.EPOCH.plusNanos(123456789));
        final var processes = new TaskProcessFixture(process, () -> true);
        final var context = processes.on(context(dir));
        runner.answering("{{.State.Pid}}", "123 a1b2c3d4e5f6");
        for (String actual :
                java.util.List.of("porelo-my-app-review-1", "porelo-my-app_review-1")) {
            final Path state = context.paths().tasks().containerState(actual);
            Sidecar.recordId(state, "a".repeat(64));
            new TaskProfile(
                            1,
                            "example",
                            TaskMode.SHELL,
                            null,
                            null,
                            "2026-11-10T00:00:00Z",
                            "allow")
                    .writeTo(state);
            new Sidecar(
                            Sidecar.VERSION,
                            "my-app",
                            "guarded",
                            "/rules",
                            "/dns",
                            "/porelo",
                            state.toString(),
                            actual.contains("_") ? "review-1" : null,
                            null,
                            null,
                            org.fuin.porelo.wire.LimitFactors.DEFAULT)
                    .writeTo(state.resolve("sidecar.json"));
            assertThat(
                            RunningClearance.set(
                                            context,
                                            actual,
                                            "deny",
                                            false,
                                            new PrintWriter(out, true),
                                            OWNER)
                                    .outcome())
                    .as(out.toString())
                    .isEqualTo(RunningClearance.Outcome.CHANGED);
            assertThat(TaskHelpers.readFrom(state).helpers())
                    .singleElement()
                    .satisfies(
                            helper ->
                                    assertThat(helper.command())
                                            .containsSequence("--task", "review-1")
                                            .containsSequence(
                                                    "--pid",
                                                    "123",
                                                    "--pid-started",
                                                    process.format()));
        }
        assertThat(processes.calls)
                .containsExactly(
                        "markOf porelo-my-app-review-1", "ask",
                        "markOf porelo-my-app_review-1", "ask");
    }
}
