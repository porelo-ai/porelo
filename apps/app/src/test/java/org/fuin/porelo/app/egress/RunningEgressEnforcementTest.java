package org.fuin.porelo.app.egress;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.shield.DnsPolicy;
import org.fuin.porelo.shield.recording.RecordingEnforcement;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.GrantedAddresses;
import org.fuin.porelo.wire.GrantedNames;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A withdrawal narrows a running task's block through the enforcement's handle and nothing else: a
 * container that stopped leaves nothing to narrow, and a handle that cannot be rebuilt refuses the
 * withdrawal loudly, with the task's records as they were.
 */
class RunningEgressEnforcementTest {

    private static final String CONTAINER = "porelo-uc-shell-1";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private RecordingEnforcement enforcement;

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
        enforcement = new RecordingEnforcement(dir.resolve("run/porelo"));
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
                        state.resolve("dns.conf").toString(),
                        "/usr/bin/porelo",
                        state.toString())
                .writeTo(state.resolve("sidecar.json"));
        Files.writeString(
                state.resolve(DnsPolicy.SERVERS_FILE),
                "server=/example.test/192.0.2.53\n",
                StandardCharsets.UTF_8);
        org.fuin.porelo.wire.HelperPid.record(state.resolve("dnsmasq.pid"));
        GrantedNames.add(state, "example.test");
        GrantedAddresses.add(state, "example.test", "203.0.113.7");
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
                                return new RunningEgress(context, enforcement)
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
    void aPartialFirewallRefusalRecordsNoWithdrawalAndKeepsAllAddressRecords() throws IOException {
        GrantedAddresses.add(state, "api.example.test", "203.0.113.8");
        final int[] withdrawn = {0};
        enforcement.withdrawing =
                () -> {
                    if (++withdrawn[0] == 2) {
                        throw new IllegalStateException("second address refused");
                    }
                };

        assertThat(narrow().outcome()).isEqualTo(RunningEgress.Outcome.FAILED);
        assertThat(GrantedNames.covers(state, "example.test")).isTrue();
        assertThat(GrantedNames.sequence(state)).isZero();
        assertThat(GrantedNames.withdrawnAfter(state, "api.example.test", 0)).isFalse();
        assertThat(GrantedAddresses.forCovered(state, "example.test", List.of()))
                .containsExactly("203.0.113.7", "203.0.113.8");
    }

    @Test
    void aNarrowWaitingOnTheGrantLockRemovesAnAddressRecordedMeanwhile() throws Exception {
        final LiveEnforcement block = new LiveEnforcement(enforcement);
        block.live().add("203.0.113.7");
        try (ShieldWatchEnforcementTest.HeldGrants held =
                new ShieldWatchEnforcementTest.HeldGrants(state)) {
            final java.util.concurrent.CountDownLatch started =
                    new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.CompletableFuture<RunningEgress.Withdrawal> withdrawal =
                    java.util.concurrent.CompletableFuture.supplyAsync(
                            () -> {
                                started.countDown();
                                return new RunningEgress(context, block)
                                        .narrow(
                                                CONTAINER,
                                                List.of("example.test"),
                                                RunningEgress.Scope.RUN,
                                                false);
                            });
            assertThat(started.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> withdrawal.get(200, java.util.concurrent.TimeUnit.MILLISECONDS))
                    .isInstanceOf(java.util.concurrent.TimeoutException.class);
            held.change("record");
            block.live().add("203.0.113.8");
            held.release();

            assertThat(withdrawal.get(10, java.util.concurrent.TimeUnit.SECONDS).outcome())
                    .isEqualTo(RunningEgress.Outcome.NARROWED);
        }
        assertThat(enforcement.calls).contains("withdraw 203.0.113.7", "withdraw 203.0.113.8");
        assertThat(block.live()).isEmpty();
        assertThat(GrantedAddresses.forCovered(state, "example.test", List.of())).isEmpty();
        assertThat(GrantedNames.all(state)).isEmpty();
    }

    @Test
    void withdrawingAParentRemovesItsSubdomainAddressesAndRecords() throws IOException {
        GrantedAddresses.add(state, "api.example.test", "203.0.113.8");
        GrantedAddresses.add(state, "other.test", "203.0.113.9");

        final RunningEgress.Withdrawal taken = narrow();

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(enforcement.calls)
                .contains("withdraw 203.0.113.7", "withdraw 203.0.113.8")
                .doesNotContain("withdraw 203.0.113.9");
        assertThat(GrantedAddresses.forCovered(state, "example.test", List.of())).isEmpty();
        assertThat(GrantedAddresses.forName(state, "other.test")).containsExactly("203.0.113.9");
        assertThat(GrantedNames.withdrawnAfter(state, "api.example.test", 0)).isTrue();
    }

    @Test
    void anAddressAnotherGrantStillCoversStaysOpenWhenAParentIsWithdrawn() throws IOException {
        GrantedNames.add(state, "other.test");
        GrantedAddresses.add(state, "other.test", "203.0.113.7");
        GrantedAddresses.add(state, "api.example.test", "203.0.113.8");

        final RunningEgress.Withdrawal taken = narrow();

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(enforcement.calls)
                .as("the shared address stays open under the grant that remains")
                .contains("withdraw 203.0.113.8")
                .doesNotContain("withdraw 203.0.113.7");
        assertThat(GrantedAddresses.forName(state, "example.test")).isEmpty();
        assertThat(GrantedAddresses.forName(state, "api.example.test")).isEmpty();
        assertThat(GrantedAddresses.forName(state, "other.test")).containsExactly("203.0.113.7");
        assertThat(GrantedNames.all(state)).containsExactly("other.test");
    }

    @Test
    void theAddressesGoToTheHandleTheEnforcementRebuilt() {
        final RunningEgress.Withdrawal taken = narrow();

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(enforcement.calls)
                .containsExactly(
                        "enforced " + CONTAINER + " run " + mark(), "withdraw 203.0.113.7");
        assertThat(runner.lines())
                .as("no process id is asked for and no firewall command runs outside the handle")
                .noneMatch(line -> line.contains("nsenter") || line.contains("{{.State.Pid}}"));
        assertThat(runtime.state().asked)
                .as("nor is the runtime asked for one")
                .noneMatch(asked -> asked.startsWith("pidOf") || asked.startsWith("processOf"));
    }

    @Test
    void aContainerThatStoppedMeanwhileHasNothingLeftToNarrow() {
        enforcement.running = false;

        final RunningEgress.Withdrawal taken = narrow();

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(enforcement.calls).containsExactly("enforced " + CONTAINER + " run " + mark());
    }

    @Test
    void aHandleThatCannotBeRebuiltIsLoudAndNeverNarrowed() {
        enforcement.lost = "the process of " + CONTAINER + " cannot be found though it runs";

        final RunningEgress.Withdrawal taken = narrow();

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.FAILED);
        assertThat(taken.detail()).contains("cannot be found though it runs");
        assertThat(GrantedNames.all(state))
                .as("the grant is kept, so the withdrawal can be asked again")
                .containsExactly("example.test");
    }

    @Test
    void aWithdrawalThatFailsAsTheContainerStopsHasNarrowedIt() {
        enforcement.withdrawing =
                () -> {
                    // The container stopped under the withdrawal: its block went with it.
                    enforcement.running = false;
                    throw new org.fuin.porelo.shield.EnforcementException(
                            "nft ran into a gone task");
                };

        final RunningEgress.Withdrawal taken = narrow();

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(GrantedNames.all(state)).as("nothing is left to withdraw").isEmpty();
    }

    @Test
    void aWithdrawalTheFirewallRefusedKeepsTheGrantAndASecondOneTakesItOut() throws IOException {
        final int[] failures = {1};
        enforcement.withdrawing =
                () -> {
                    if (failures[0]-- > 0) {
                        throw new IllegalStateException("nft answered an error");
                    }
                };

        final RunningEgress.Withdrawal first = narrow();

        assertThat(first.outcome()).isEqualTo(RunningEgress.Outcome.FAILED);
        assertThat(GrantedNames.withdrawnAfter(state, "example.test", 0)).isFalse();
        assertThat(first.detail()).contains("nft answered an error");
        assertThat(GrantedNames.all(state))
                .as("the grant is kept while its address is still in the firewall")
                .containsExactly("example.test");
        assertThat(GrantedAddresses.forName(state, "example.test")).containsExactly("203.0.113.7");

        final RunningEgress.Withdrawal second = narrow();

        assertThat(second.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(enforcement.calls)
                .as("the second withdrawal takes the address out again")
                .containsExactly(
                        "enforced " + CONTAINER + " run " + mark(),
                        "withdraw 203.0.113.7",
                        "enforced " + CONTAINER + " run " + mark(),
                        "enforced " + CONTAINER + " run " + mark(),
                        "withdraw 203.0.113.7");
        assertThat(GrantedNames.all(state)).isEmpty();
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
                            assertThat(enforcement.calls)
                                    .as("nothing withdrawn from the firewall meanwhile")
                                    .noneMatch(call -> call.startsWith("withdraw"));
                            assertThat(GrantedNames.all(state))
                                    .as("the grant as it was")
                                    .containsExactly("example.test");
                            assertThat(GrantedAddresses.forName(state, "example.test"))
                                    .as("its address record as it was")
                                    .containsExactly("203.0.113.7");
                            return withdrawal;
                        });

        assertThat(pending.get(15, java.util.concurrent.TimeUnit.SECONDS).outcome())
                .isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(enforcement.calls).contains("withdraw 203.0.113.7");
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
                            enforcement.running = false;
                            return withdrawal;
                        });

        assertThat(pending.get(15, java.util.concurrent.TimeUnit.SECONDS).outcome())
                .isEqualTo(RunningEgress.Outcome.NOT_RUNNING);
        assertThat(enforcement.calls).as("no block asked for").isEmpty();
        assertThat(GrantedNames.all(state)).containsExactly("example.test");
        assertThat(GrantedAddresses.forName(state, "example.test")).containsExactly("203.0.113.7");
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
        assertThat(enforcement.calls).as("no block of either run asked for").isEmpty();
        assertThat(GrantedNames.all(state)).containsExactly("example.test");
        assertThat(GrantedAddresses.forName(state, "example.test")).containsExactly("203.0.113.7");
    }

    @Test
    void aNarrowPinnedToOneRunWithdrawsNothingFromARunStartedAgainUnderItsName() {
        final String first = mark();
        // The run the narrow read ends, and its task is started again under the same name, just
        // before the block is rebuilt.
        final java.util.concurrent.atomic.AtomicBoolean restarted =
                new java.util.concurrent.atomic.AtomicBoolean();
        enforcement.runs =
                run -> {
                    if (restarted.compareAndSet(false, true)) {
                        task.run++;
                    }
                    return run.value().equals(mark());
                };

        final RunningEgress.Withdrawal taken = narrow();

        assertThat(enforcement.calls)
                .as("the block of the run it read, which ended, and nothing of the new one")
                .containsExactly("enforced " + CONTAINER + " run " + first);
        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(mark()).as("another run of the same name").isNotEqualTo(first);
    }

    @Test
    void aWithdrawalWhoseRunWasStartedAgainUnderItHasNarrowedThatRun() {
        final String first = mark();
        enforcement.runs = run -> run.value().equals(mark());
        enforcement.withdrawing =
                () -> {
                    // Its run ended under the withdrawal, and another run of the same name began.
                    task.run++;
                    throw new org.fuin.porelo.shield.EnforcementException(
                            "nft ran into a run that ended");
                };

        final RunningEgress.Withdrawal taken = narrow();

        assertThat(taken.outcome())
                .as("the run it narrowed reaches nothing any more, whatever the new one does")
                .isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(enforcement.calls)
                .as("asked whether the same run stopped, never the new one by its name")
                .containsExactly(
                        "enforced " + CONTAINER + " run " + first,
                        "withdraw 203.0.113.7",
                        "enforced " + CONTAINER + " run " + first);
        assertThat(GrantedNames.all(state)).isEmpty();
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
        assertThat(enforcement.calls).isEmpty();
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
                                                            new RunningEgress(hurried, enforcement)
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
        assertThat(enforcement.calls).as("nothing withdrawn").isEmpty();
        assertThat(GrantedNames.all(state)).containsExactly("example.test");
        assertThat(GrantedAddresses.forName(state, "example.test")).containsExactly("203.0.113.7");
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
        return new RunningEgress(context, enforcement, clock)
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

    /** The mark of the task's current run, as the runtime gives it. */
    private String mark() {
        return context.containers().markOf(CONTAINER).orElseThrow().value();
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
        return new RunningEgress(context, enforcement)
                .narrow(CONTAINER, List.of("example.test"), RunningEgress.Scope.RUN, false);
    }
}
