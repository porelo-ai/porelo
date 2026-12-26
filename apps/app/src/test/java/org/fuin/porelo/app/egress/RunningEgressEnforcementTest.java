package org.fuin.porelo.app.egress;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.GrantedNames;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Widening and narrowing a running task while others change it: a withdrawal waits for a restart of
 * its task and for its grants, acts on one run alone, and leaves the firewall as it is.
 */
class RunningEgressEnforcementTest {

    private static final String CONTAINER = "porelo-uc-shell-1";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private PoreloContext context;

    private Path state;

    private RecordingRuntime.Task task;

    @BeforeEach
    void runningTaskWithAGrant() throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                        .withRuntimes(settings -> runtime);
        task = new RecordingRuntime.Task(CONTAINER, "c0ffee");
        task.running = true;
        runtime.state().tasks.put(CONTAINER, task);
        state = dir.resolve("run/porelo").resolve(CONTAINER);
        Files.createDirectories(state);
        new Sidecar(
                        Sidecar.VERSION,
                        "uc",
                        "guarded",
                        state.resolve("r.nft").toString(),
                        "/usr/bin/porelo",
                        state.toString())
                .writeTo(state.resolve("sidecar.json"));
        org.fuin.porelo.app.LegacyTaskFixture.resolverAndProxy(state, state);
        GrantedNames.add(state, "example.test");
    }

    @Test
    void aWidenWaitingOnTheGrantLockSupersedesTheWithdrawal() throws Exception {
        try (ShieldWatchEnforcementTest.HeldGrants held =
                new ShieldWatchEnforcementTest.HeldGrants(state)) {
            final java.util.concurrent.CountDownLatch started =
                    new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.CompletableFuture<RunningEgress.Effect> widening =
                    java.util.concurrent.CompletableFuture.supplyAsync(
                            () -> {
                                started.countDown();
                                return new RunningEgress(context)
                                        .widen(
                                                CONTAINER,
                                                List.of("example.test"),
                                                RunningEgress.Scope.RUN,
                                                false);
                            });
            assertThat(started.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> widening.get(200, java.util.concurrent.TimeUnit.MILLISECONDS))
                    .isInstanceOf(java.util.concurrent.TimeoutException.class);
            held.change("withdraw");
            held.release();

            assertThat(widening.get(10, java.util.concurrent.TimeUnit.SECONDS).outcome())
                    .isEqualTo(RunningEgress.Outcome.WIDENED);
        }
        assertThat(GrantedNames.covers(state, "example.test")).isTrue();
        assertThat(GrantedNames.withdrawnAfter(state, "example.test", 0)).isFalse();
    }

    @Test
    void aWithdrawalLeavesTheFirewallAsItIs() {
        assertThat(narrow().outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);

        assertThat(GrantedNames.all(state)).isEmpty();
        assertThat(runner.lines())
                .as("no address of a name is in it")
                .noneMatch(line -> line.contains("nsenter") || line.contains("nft"));
    }

    @Test
    void aNarrowWaitsForAResumeOfTheTask() throws Exception {
        final java.util.concurrent.CountDownLatch checked = passedItsFirstCheck();
        final java.util.concurrent.atomic.AtomicReference<Thread> narrowing =
                new java.util.concurrent.atomic.AtomicReference<>();
        // Held as a resume holds it, while it starts the task again.
        final java.util.concurrent.FutureTask<RunningEgress.Withdrawal> pending =
                FileLocks.holding(
                        state.resolveSibling(CONTAINER + ".resume.lock"),
                        () -> {
                            final var withdrawal = started(narrowing);
                            awaited(checked);
                            org.fuin.porelo.app.base.Races.waitsAtTheLock(narrowing);
                            assertThat(withdrawal.isDone())
                                    .as("a narrow waits while a resume holds its lock")
                                    .isFalse();
                            assertThat(GrantedNames.all(state))
                                    .as("the grant as it was")
                                    .containsExactly("example.test");
                            return withdrawal;
                        });

        assertThat(pending.get(15, java.util.concurrent.TimeUnit.SECONDS).outcome())
                .isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(GrantedNames.all(state)).isEmpty();
    }

    @Test
    void aNarrowAfterAResumeThatStoppedItsTaskAgainAnswersNotRunning() throws Exception {
        final java.util.concurrent.CountDownLatch checked = passedItsFirstCheck();
        final java.util.concurrent.atomic.AtomicReference<Thread> narrowing =
                new java.util.concurrent.atomic.AtomicReference<>();
        // Held as a resume holds it: the task runs while it is started again, and the resume
        // then unwinds and stops it again.
        final java.util.concurrent.FutureTask<RunningEgress.Withdrawal> pending =
                FileLocks.holding(
                        state.resolveSibling(CONTAINER + ".resume.lock"),
                        () -> {
                            final var withdrawal = started(narrowing);
                            awaited(checked);
                            org.fuin.porelo.app.base.Races.waitsAtTheLock(narrowing);
                            // Stopped only now, past the narrow's first look at whether it runs:
                            // only its read under the locks can find it stopped.
                            task.running = false;
                            return withdrawal;
                        });

        assertThat(pending.get(15, java.util.concurrent.TimeUnit.SECONDS).outcome())
                .isEqualTo(RunningEgress.Outcome.NOT_RUNNING);
        assertThat(GrantedNames.all(state)).containsExactly("example.test");
    }

    @Test
    void aNarrowWhoseRunChangesBetweenItsReadsUnderTheLocksWithdrawsNothing() {
        final java.util.concurrent.atomic.AtomicInteger listings =
                new java.util.concurrent.atomic.AtomicInteger();
        // The task is started again right after the inventory under the locks listed it: the
        // task it listed is the earlier run's.
        runtime.state()
                .after
                .put(
                        "poreloTasks",
                        () -> {
                            if (listings.incrementAndGet() == 2) {
                                task.run++;
                            }
                        });

        final RunningEgress.Withdrawal taken = narrow();

        assertThat(listings).as("the first look and the read under the locks").hasValue(2);
        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NOT_RUNNING);
        assertThat(taken.detail()).contains("changed while it was read");
        assertThat(GrantedNames.all(state)).containsExactly("example.test");
    }

    @Test
    void aNarrowOfATaskWhoseStateDirectoryIsGoneSaysItsStateIsMissing() throws IOException {
        // As after a host restart, before a resume made it again: the container runs.
        try (var files = Files.walk(state)) {
            for (final Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
        final List<Path> beside;
        try (var files = Files.list(state.getParent())) {
            beside = files.toList();
        }

        final RunningEgress.Withdrawal taken = narrow();

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NOT_RUNNING);
        assertThat(taken.detail())
                .isEqualTo(
                        "the state of "
                                + CONTAINER
                                + " is missing, so nothing of it can be withdrawn");
        assertThat(state).as("its lock made nothing again").doesNotExist();
        try (var files = Files.list(state.getParent())) {
            assertThat(files.toList())
                    .as("no lock left beside it")
                    .containsExactlyInAnyOrderElementsOf(beside);
        }
    }

    @Test
    void aNarrowWaitingPastTheBoundForARestartIsRefusedAndWithdrawsNothing() throws Exception {
        // The least factor makes the bound a tenth of its default.
        final PoreloContext hurried =
                context.withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.1"));
        // Held as a restart holds it, until the narrow has answered.
        final RunningEgress.Withdrawal taken =
                FileLocks.holding(
                        state.resolveSibling(CONTAINER + ".resume.lock"),
                        () -> {
                            final java.util.concurrent.FutureTask<RunningEgress.Withdrawal>
                                    withdrawal =
                                            new java.util.concurrent.FutureTask<>(
                                                    () ->
                                                            new RunningEgress(hurried)
                                                                    .narrow(
                                                                            CONTAINER,
                                                                            List.of("example.test"),
                                                                            RunningEgress.Scope.RUN,
                                                                            false));
                            final Thread thread = new Thread(withdrawal, "narrow");
                            thread.setDaemon(true);
                            thread.start();
                            try {
                                return withdrawal.get(15, java.util.concurrent.TimeUnit.SECONDS);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                                throw new IOException("the narrow was interrupted", ex);
                            } catch (java.util.concurrent.ExecutionException
                                    | java.util.concurrent.TimeoutException ex) {
                                throw new IOException("the narrow did not answer while held", ex);
                            }
                        });

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.FAILED);
        assertThat(taken.detail())
                .isEqualTo("a restart of " + CONTAINER + " is running, try again");
        assertThat(GrantedNames.all(state)).containsExactly("example.test");
    }

    @Test
    void aWaitOfMoreThanThreeSecondsForARestartIsSaidOnce() {
        final java.io.StringWriter said = new java.io.StringWriter();

        final RunningEgress.Withdrawal taken = narrowWaiting(3_500_000_000L, said);

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(said.toString())
                .isEqualTo("porelo: waited 3 s for the task's restart" + System.lineSeparator());
    }

    @Test
    void aWaitOfLessThanThreeSecondsForARestartIsNotSaid() {
        final java.io.StringWriter said = new java.io.StringWriter();

        final RunningEgress.Withdrawal taken = narrowWaiting(2_900_000_000L, said);

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(said.toString()).isEmpty();
    }

    /**
     * Narrows by a clock that has gone on by the time given once the narrow began to wait for a
     * restart, and stands there.
     */
    private RunningEgress.Withdrawal narrowWaiting(
            final long waited, final java.io.StringWriter said) {
        final java.util.concurrent.atomic.AtomicBoolean begun =
                new java.util.concurrent.atomic.AtomicBoolean();
        final java.util.function.LongSupplier clock = () -> begun.getAndSet(true) ? waited : 0L;
        return new RunningEgress(context, clock)
                .narrow(
                        CONTAINER,
                        List.of("example.test"),
                        RunningEgress.Scope.RUN,
                        false,
                        new java.io.PrintWriter(said));
    }

    /**
     * Counts down once the inventory answered its first listing, so what a test changes after it is
     * not in the narrow's first look at whether the task runs.
     */
    private java.util.concurrent.CountDownLatch passedItsFirstCheck() {
        final java.util.concurrent.CountDownLatch checked =
                new java.util.concurrent.CountDownLatch(1);
        runtime.state().after.put("poreloTasks", checked::countDown);
        return checked;
    }

    /** Starts a narrow in a thread of its own, named to the test once it is made. */
    private java.util.concurrent.FutureTask<RunningEgress.Withdrawal> started(
            final java.util.concurrent.atomic.AtomicReference<Thread> narrowing) {
        final java.util.concurrent.FutureTask<RunningEgress.Withdrawal> withdrawal =
                new java.util.concurrent.FutureTask<>(this::narrow);
        final Thread thread = new Thread(withdrawal, "narrow");
        thread.setDaemon(true);
        narrowing.set(thread);
        thread.start();
        return withdrawal;
    }

    /** Waits for a latch, inside a lock that may only throw an I/O failure. */
    private static void awaited(final java.util.concurrent.CountDownLatch started)
            throws IOException {
        try {
            assertThat(started.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("the waiting narrow was interrupted", ex);
        }
    }

    private RunningEgress.Withdrawal narrow() {
        return new RunningEgress(context)
                .narrow(CONTAINER, List.of("example.test"), RunningEgress.Scope.RUN, false);
    }
}
