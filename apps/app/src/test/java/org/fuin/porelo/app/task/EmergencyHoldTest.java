package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Pins that an emergency stop holds the account's unattended starts until the person lifts the
 * hold: what sets it, what it refuses, what lifts it and what it leaves.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class EmergencyHoldTest {

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void aStopWithNothingRunningHoldsAndASecondStopKeepsTheHold(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);

        final TaskPanic.Result first = new TaskPanic(context).panic(false, "cli");
        final TaskPanic.Result second = new TaskPanic(context).panic(false, "daemon");

        assertThat(first.tasks()).isEmpty();
        assertThat(first.holdFailed()).isNull();
        assertThat(first.hold())
                .isNotNull()
                .satisfies(
                        hold -> {
                            assertThat(hold.kind()).isEqualTo(StartsHolds.EMERGENCY);
                            assertThat(hold.by()).isEqualTo("person:cli");
                            assertThat(hold.since()).isNotEmpty();
                            assertThat(hold.reasons()).isNull();
                        });
        assertThat(second.hold())
                .as("a second stop keeps the hold that stands")
                .isEqualTo(first.hold());
        assertThat(new StartsHolds(context).holds())
                .as("read anew, as by porelod after its restart")
                .contains(first.hold());
    }

    @Test
    void aStopOverTheSocketNamesThePersonsSocket(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);

        assertThat(new TaskPanic(context).panic(false, "daemon").hold())
                .isNotNull()
                .extracting(StartsHolds.Hold::by)
                .isEqualTo("person:socket");
    }

    @Test
    void aDryRunSetsNothingAndAnswersTheHoldThatStands(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);

        assertThat(new TaskPanic(context).panic(true, "cli").hold()).isNull();
        assertThat(new StartsHolds(context).emergency()).as("a dry run sets nothing").isNull();

        final StartsHolds.Hold set = new TaskPanic(context).panic(false, "cli").hold();
        assertThat(new TaskPanic(context).panic(true, "cli").hold()).isEqualTo(set);
    }

    @Test
    void anUnattendedStartAfterTheStopIsRefusedAndNamesTheLift(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        new TaskPanic(context).panic(false, "cli");

        final TaskLaunch launch = launcher(context, request(dir).prompt("echo marker").build());

        assertThat(launch.heldBeforeAnything()).isTrue();
        assertThat(launch.startsHeld())
                .extracting(StartsHolds.Hold::kind)
                .containsExactly(StartsHolds.EMERGENCY);
        assertThat(StartsHolds.said(launch.startsHeld()).replaceAll(" \\(\\d{4}-[^)]*\\)", ""))
                .isEqualTo(
                        "unattended starts of this account are held after an emergency stop;"
                                + " nothing was made, and 'porelo lift emergency' lets them go on");
    }

    @Test
    void anAttendedStartGoesOnWhileTheHoldStands(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        new TaskPanic(context).panic(false, "cli");

        assertThat(launcher(context, request(dir).build()).heldBeforeAnything()).isFalse();
    }

    @Test
    void theLiftEndsTheHoldAloneAndTheEventLogNamesWhoSetAndLiftedIt(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final StartsHolds.Hold hold = new TaskPanic(context).panic(false, "cli").hold();
        assertThat(hold).isNotNull();

        assertThat(new StartsHolds(context).lift(StartsHolds.EMERGENCY, hold.id(), "person:socket"))
                .isEqualTo(StartsHolds.Lifted.LIFTED);

        assertThat(new StartsHolds(context).emergency()).isNull();
        assertThat(new StartsHolds(context).lift(StartsHolds.EMERGENCY, hold.id(), "person:cli"))
                .as("a second lift of the same hold")
                .isEqualTo(StartsHolds.Lifted.NOT_HELD);
        final List<Map<String, Object>> events = EventLog.of(context).entries(null);
        assertThat(events)
                .filteredOn(entry -> "starts-held".equals(entry.get("kind")))
                .singleElement()
                .satisfies(
                        entry ->
                                assertThat(String.valueOf(entry.get("detail")))
                                        .contains("kind emergency")
                                        .contains("by person:cli"));
        assertThat(events)
                .filteredOn(entry -> "starts-lifted".equals(entry.get("kind")))
                .singleElement()
                .satisfies(
                        entry ->
                                assertThat(String.valueOf(entry.get("detail")))
                                        .contains("kind emergency")
                                        .contains("by person:socket"));
    }

    @Test
    void aStopWaitsForAStartThatIsMakingItsContainer(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final java.util.concurrent.CountDownLatch making =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch made = new java.util.concurrent.CountDownLatch(1);
        final java.util.List<String> order =
                java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        final Thread start =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        new StartsHolds(context)
                                                .unlessHeld(
                                                        () -> {
                                                            assertThat(
                                                                            new StartsHolds(context)
                                                                                    .holds())
                                                                    .isEmpty();
                                                            making.countDown();
                                                            try {
                                                                made.await();
                                                            } catch (InterruptedException ex) {
                                                                throw new IOException(ex);
                                                            }
                                                            order.add("container made");
                                                            return "";
                                                        });
                                    } catch (IOException ex) {
                                        throw new IllegalStateException(ex);
                                    }
                                });
        making.await();

        final Thread stop =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    new StartsHolds(context).holdEmergency("person:cli");
                                    order.add("hold set");
                                });
        Thread.sleep(200);
        assertThat(order).as("the stop waits while the start makes its container").isEmpty();
        made.countDown();
        start.join(5000);
        stop.join(5000);

        assertThat(order).containsExactly("container made", "hold set");
    }

    @Test
    void aStopWhoseLockAHungStartHoldsStillHoldsWithinItsBound(@TempDir Path dir) throws Exception {
        // Machines at a tenth: the stop waits one second for the lock, not ten.
        final PoreloContext context =
                context(dir)
                        .withLimits(
                                new org.fuin.porelo.wire.LimitFactors(
                                        java.math.BigDecimal.ONE,
                                        new java.math.BigDecimal("0.1"),
                                        java.math.BigDecimal.ONE,
                                        java.math.BigDecimal.ONE));
        final java.util.concurrent.CountDownLatch making =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch hung = new java.util.concurrent.CountDownLatch(1);
        // A start whose podman create never comes back, holding the lock a stop sets its hold
        // under.
        final Thread start =
                Thread.ofPlatform()
                        .daemon()
                        .start(
                                () -> {
                                    try {
                                        new StartsHolds(context)
                                                .unlessHeld(
                                                        () -> {
                                                            making.countDown();
                                                            try {
                                                                hung.await();
                                                            } catch (InterruptedException ex) {
                                                                throw new IOException(ex);
                                                            }
                                                            return "";
                                                        });
                                    } catch (IOException ex) {
                                        throw new IllegalStateException(ex);
                                    }
                                });
        making.await();
        try {
            final java.util.concurrent.atomic.AtomicReference<TaskPanic.Result> stopped =
                    new java.util.concurrent.atomic.AtomicReference<>();
            final Thread stop =
                    Thread.ofPlatform()
                            .daemon()
                            .start(() -> stopped.set(new TaskPanic(context).panic(false, "cli")));
            stop.join(5000);
            assertThat(stop.isAlive()).as("the stop goes on past the lock's bound").isFalse();
            assertThat(stopped.get().holdFailed()).as("nothing failed").isNull();
            final StartsHolds.Hold hold = stopped.get().hold();
            assertThat(hold).isNotNull();

            // What List and Watch read: answered while the lock is still held.
            final java.util.concurrent.atomic.AtomicReference<StartsHolds.Hold> read =
                    new java.util.concurrent.atomic.AtomicReference<>();
            final Thread list =
                    Thread.ofPlatform()
                            .daemon()
                            .start(() -> read.set(new StartsHolds(context).emergency()));
            list.join(5000);
            assertThat(list.isAlive())
                    .as("a read of the holds does not wait on the lock")
                    .isFalse();
            assertThat(read.get()).as("the hold stands").isEqualTo(hold);
        } finally {
            hung.countDown();
            start.join(5000);
        }
    }

    @Test
    void aLiftWhoseFileCannotBeRemovedSaysTheHoldStandsAndEndsSeventy(@TempDir Path dir)
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                "root".equals(System.getProperty("user.name")), "root removes what it likes");
        final PoreloContext context = context(dir);
        final StartsHolds.Hold hold = new TaskPanic(context).panic(false, "cli").hold();
        assertThat(hold).isNotNull();
        final Path state = context.paths().tasks().startsEmergency().getParent();
        final var before = Files.getPosixFilePermissions(state);
        Files.setPosixFilePermissions(
                state, java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"));
        try {
            assertThatThrownBy(
                            () ->
                                    new StartsHolds(context)
                                            .lift(StartsHolds.EMERGENCY, hold.id(), "person:cli"))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("the hold stands");
            final StringWriter err = new StringWriter();
            assertThat(command(new LiftCommand(), context, new StringWriter(), err, "emergency"))
                    .isEqualTo(70);
            assertThat(err.toString()).contains("the hold stands");
        } finally {
            Files.setPosixFilePermissions(state, before);
        }
        assertThat(new StartsHolds(context).emergency()).isEqualTo(hold);
        assertThat(Files.readAllLines(context.paths().eventLog()))
                .as("the log says the lift failed after it said the lift")
                .anyMatch(line -> line.contains("the lift failed") && line.contains(hold.id()));
    }

    @Test
    void theHostsHoldIsNoneAPersonLifts(@TempDir Path dir) throws Exception {
        assertThat(new StartsHolds(context(dir)).lift(StartsHolds.HOST, "any", "person:cli"))
                .isEqualTo(StartsHolds.Lifted.NOT_LIFTABLE);
    }

    @Test
    void aLiftThatCannotBeTracedLeavesTheHoldStanding(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final StartsHolds.Hold hold = new TaskPanic(context).panic(false, "cli").hold();
        assertThat(hold).isNotNull();
        // The event log's file becomes a directory: no event can be appended.
        final Path log = context.paths().eventLog();
        Files.deleteIfExists(log);
        Files.createDirectories(log);

        assertThatThrownBy(
                        () ->
                                new StartsHolds(context)
                                        .lift(StartsHolds.EMERGENCY, hold.id(), "person:cli"))
                .isInstanceOf(IOException.class);
        assertThat(new StartsHolds(context).emergency()).isEqualTo(hold);
    }

    @Test
    void aHoldThatDoesNotReadStandsAndOnlyItsOwnLiftEndsIt(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path file = context.paths().tasks().startsEmergency();
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{not json");

        final StartsHolds.Hold unread = new StartsHolds(context).emergency();
        assertThat(unread).isNotNull();
        assertThat(unread.id()).startsWith("unreadable-");
        assertThat(
                        launcher(context, request(dir).prompt("echo marker").build())
                                .heldBeforeAnything())
                .isTrue();

        Files.writeString(file, "{also not json");
        assertThat(new StartsHolds(context).lift(StartsHolds.EMERGENCY, unread.id(), "person:cli"))
                .as("the file changed since it was read")
                .isEqualTo(StartsHolds.Lifted.NOT_HELD);

        final StartsHolds.Hold now = new StartsHolds(context).emergency();
        assertThat(now).isNotNull();
        assertThat(new StartsHolds(context).lift(StartsHolds.EMERGENCY, now.id(), "person:cli"))
                .isEqualTo(StartsHolds.Lifted.LIFTED);
        assertThat(new StartsHolds(context).emergency()).isNull();
    }

    @Test
    void panicWithNothingRunningSaysTheHoldAndTheLift(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();

        final int code = panic(context, out, err);

        assertThat(code).isZero();
        assertThat(out.toString().replaceAll("since \\S+;", "since <since>;"))
                .contains("nothing is running")
                .contains(
                        "held      unattended starts of this account, since <since>; attended"
                                + " starts go on, and 'porelo lift emergency' lets them go on");
        assertThat(err.toString()).isEmpty();
    }

    @Test
    void panicWhoseHoldCannotBeWrittenSaysSoAndEndsNonZero(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        // Where the hold's file would go stands a directory with a file in it: no hold is written.
        final Path file = context.paths().tasks().startsEmergency();
        Files.createDirectories(file.resolve("taken"));
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();

        final int code = panic(context, out, err);

        assertThat(code).isEqualTo(70);
        assertThat(err.toString()).startsWith("porelo: unattended starts are not held: ");
    }

    @Test
    void liftEmergencyAtTheCommandLineEndsTheHold(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        new TaskPanic(context).panic(false, "cli");
        final StringWriter out = new StringWriter();

        final int code = command(new LiftCommand(), context, out, new StringWriter(), "emergency");

        assertThat(code).isZero();
        assertThat(out.toString()).isEqualTo("unattended starts of this account go on\n");
        assertThat(new StartsHolds(context).emergency()).isNull();
        final StringWriter again = new StringWriter();
        assertThat(command(new LiftCommand(), context, again, new StringWriter(), "emergency"))
                .isZero();
        assertThat(again.toString())
                .isEqualTo("no emergency stop holds this account's unattended starts\n");
    }

    @Test
    void aStopOfEveryTaskWhileTheHostHoldsLeavesOnlyTheHostsHoldAndNoneOnceItIsReleased(
            @TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final StartsHolds holds = new StartsHolds(context);
        holds.changeHost(java.util.Set.of(StartsHolds.LOCK), java.util.Set.of());
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();

        final int code = command(new TaskStopCommand(), context, out, err, "--all");

        assertThat(code).as(err.toString()).isZero();
        assertThat(holds.holds())
                .as("the host's lock keeps the starts, and the stop writes no hold of its own")
                .extracting(StartsHolds.Hold::kind, StartsHolds.Hold::reasons)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                StartsHolds.HOST, List.of(StartsHolds.LOCK)));
        assertThat(out.toString()).doesNotContain("lift emergency").doesNotContain("held ");

        holds.changeHost(java.util.Set.of(), java.util.Set.of(StartsHolds.LOCK));

        assertThat(holds.holds()).as("re-admitted, nothing holds the starts").isEmpty();
    }

    @Test
    void panicWhileTheHostHoldsWritesTheEmergencyHoldThatOutlastsTheHosts(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final StartsHolds holds = new StartsHolds(context);
        holds.changeHost(java.util.Set.of(StartsHolds.LOCK), java.util.Set.of());

        assertThat(panic(context, new StringWriter(), new StringWriter())).isZero();

        assertThat(holds.holds())
                .extracting(StartsHolds.Hold::kind)
                .containsExactly(StartsHolds.EMERGENCY, StartsHolds.HOST);

        holds.changeHost(java.util.Set.of(), java.util.Set.of(StartsHolds.LOCK));

        assertThat(holds.holds())
                .as("the person's own emergency stop keeps its hold")
                .extracting(StartsHolds.Hold::kind)
                .containsExactly(StartsHolds.EMERGENCY);
    }

    private static int panic(
            final PoreloContext context, final StringWriter out, final StringWriter err) {
        return command(new PanicCommand(), context, out, err);
    }

    private static int command(
            final Object command,
            final PoreloContext context,
            final StringWriter out,
            final StringWriter err,
            final String... arguments) {
        final CommandLine line =
                new CommandLine(
                        command,
                        new CommandLine.IFactory() {
                            @Override
                            public <K> K create(final Class<K> type) throws Exception {
                                final K made = CommandLine.defaultFactory().create(type);
                                if (made
                                        instanceof
                                        org.fuin.porelo.app.base.PoreloFactory.ContextAware aware) {
                                    aware.setContext(context);
                                }
                                return made;
                            }
                        });
        if (command instanceof org.fuin.porelo.app.base.PoreloFactory.ContextAware aware) {
            aware.setContext(context);
        }
        line.setOut(new PrintWriter(out, true));
        line.setErr(new PrintWriter(err, true));
        return line.execute(arguments);
    }

    private static LaunchRequest.Builder request(final Path dir) throws IOException {
        return StartRunPinTest.request(StartRunPinTest.projectFile(dir, StartRunPinTest.MINIMAL));
    }

    private PoreloContext context(final Path dir) throws IOException {
        return StartRunPinTest.context(runner, dir);
    }

    private static TaskLaunch launcher(final PoreloContext context, final LaunchRequest request) {
        return new TaskLaunch(
                context,
                request,
                new StartSteps(step -> {}, new PrintWriter(new StringWriter())),
                new HostPerson(context),
                null);
    }
}
