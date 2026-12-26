package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Pins the account's side of the host's hold: the host's program sets and takes its reasons as the
 * account, every unattended start is refused while one is left, no person lifts it, and a hold that
 * does not read stands.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class HostHoldTest {

    private final FakeCommandRunner runner = new FakeCommandRunner();

    // A hold's stop must see a container started under the same lock, or no container made.
    @Test
    void aHostHoldWaitsForTheContainerCreationGate(@TempDir Path dir) throws Exception {
        final StartsHolds holds = new StartsHolds(context(dir));
        final var entered = new CountDownLatch(1);
        final var proceed = new CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            final var creating =
                    executor.submit(
                            () ->
                                    holds.unlessHeld(
                                            () -> {
                                                entered.countDown();
                                                try {
                                                    if (!proceed.await(
                                                            5,
                                                            java.util.concurrent.TimeUnit.SECONDS))
                                                        throw new IOException(
                                                                "the test did not release its"
                                                                        + " creation gate");
                                                } catch (InterruptedException ex) {
                                                    Thread.currentThread().interrupt();
                                                    throw new IOException(ex);
                                                }
                                                return Boolean.TRUE;
                                            }));
            final java.util.concurrent.Future<StartsHolds.HostChange> holding;
            try {
                assertThat(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                holding =
                        executor.submit(
                                () ->
                                        holds.changeHost(
                                                java.util.Set.of(StartsHolds.DOWN),
                                                java.util.Set.of()));
                org.assertj.core.api.Assertions.assertThatThrownBy(
                                () -> holding.get(100, java.util.concurrent.TimeUnit.MILLISECONDS))
                        .as("host changes use the container creation gate's lock")
                        .isInstanceOf(java.util.concurrent.TimeoutException.class);
            } finally {
                proceed.countDown();
            }
            assertThat(creating.get(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(holding.get(5, java.util.concurrent.TimeUnit.SECONDS).reasons())
                    .containsExactly(StartsHolds.DOWN);
        }
    }

    // Harm: a locked person's agent starts unattended while the host stops their tasks.
    @Test
    void anUnattendedStartIsRefusedByTheHostsHoldWithItsReasons(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        assertThat(hostCommand(context, "hold-starts", "lock", "down").code()).isZero();

        final TaskLaunch launch = launcher(context, request(dir).prompt("echo marker").build());

        assertThat(launch.heldBeforeAnything()).as("an unattended start is held").isTrue();
        assertThat(launch.startsHeld())
                .as("the refusal's StartsHeld names the host's hold with both reasons")
                .singleElement()
                .satisfies(
                        hold -> {
                            assertThat(hold.kind()).isEqualTo(StartsHolds.HOST);
                            assertThat(hold.by()).isEqualTo("host:porelo-host");
                            assertThat(hold.reasons()).containsExactly("lock", "down");
                        });
        assertThat(StartsHolds.said(launch.startsHeld()))
                .as("the line says who lifts it")
                .contains("by the host (lock, down)")
                .contains("lifted only by the host's administration");
        assertThat(launcher(context, request(dir).build()).heldBeforeAnything())
                .as("down holds an attended start too")
                .isTrue();
    }

    // Down refuses a person's own start with the same hold the daemon answers.
    @Test
    void anAttendedLaunchIsRefusedForDownAndReleaseLeavesLockAlone(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        hostCommand(context, "hold-starts", "lock", "down");
        final TaskLaunch launch = launcher(context, request(dir).build());
        final var err = new StringWriter();
        final StartResult result =
                launch.launch(
                        new PrintedNotices(
                                new PrintWriter(new StringWriter()), new PrintWriter(err)),
                        running -> {
                            throw new AssertionError("a held task cannot start");
                        });

        assertThat(result)
                .isInstanceOfSatisfying(
                        StartResult.Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(StartRefusal.STARTS_HELD);
                            assertThat(refused.exitCode()).isEqualTo(75);
                            assertThat(refused.nothingCreated()).isTrue();
                        });
        assertThat(err.toString())
                .contains("the host is being taken down", "starts go on after its up");
        assertThat(launch.startsHeld()).containsExactly(new StartsHolds(context).host());
        assertThat(runner.lines()).noneMatch(line -> line.contains("podman create"));

        hostCommand(context, "release-starts", "down");
        assertThat(launcher(context, request(dir).build()).heldBeforeAnything())
                .as("lock alone still permits an attended start")
                .isFalse();
        assertThat(launcher(context, request(dir).prompt("go on").build()).heldBeforeAnything())
                .as("lock still refuses an unattended start")
                .isTrue();
    }

    // Harm: a down's release lets a locked person's starts go, or one change drops the other's
    // reason.
    @Test
    void eachCommandSetsOrTakesItsOwnReasonAloneAndTheLastTakesTheHold(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);

        final Answer lock = hostCommand(context, "hold-starts", "lock");
        final StartsHolds.Hold first = new StartsHolds(context).host();
        final Answer down = hostCommand(context, "hold-starts", "down");
        final Answer again = hostCommand(context, "hold-starts", "down");
        final Answer released = hostCommand(context, "release-starts", "down");

        assertThat(answer(lock)).isEqualTo(Map.of("reasons", List.of("lock"), "changed", true));
        assertThat(answer(down))
                .isEqualTo(Map.of("reasons", List.of("lock", "down"), "changed", true));
        assertThat(answer(again))
                .as("a second run changes nothing")
                .isEqualTo(Map.of("reasons", List.of("lock", "down"), "changed", false));
        assertThat(answer(released))
                .as("the release of the down leaves the lock")
                .isEqualTo(Map.of("reasons", List.of("lock"), "changed", true));
        assertThat(new StartsHolds(context).host())
                .as("one hold all along: its id and since stay")
                .satisfies(
                        hold -> {
                            assertThat(hold.id()).isEqualTo(first.id());
                            assertThat(hold.since()).isEqualTo(first.since());
                        });

        assertThat(answer(hostCommand(context, "release-starts", "lock")))
                .isEqualTo(Map.of("reasons", List.of(), "changed", true));
        assertThat(new StartsHolds(context).holds()).as("the last reason takes the hold").isEmpty();
        final List<Map<String, Object>> events = EventLog.of(context).entries(null);
        assertThat(events)
                .filteredOn(entry -> "starts-lifted".equals(entry.get("kind")))
                .last()
                .satisfies(
                        entry ->
                                assertThat(String.valueOf(entry.get("detail")))
                                        .contains("kind host")
                                        .contains("by host:porelo-host"));
    }

    // Harm: an admit during a down lets the person's starts go between two writes.
    @Test
    void aReleaseThatHoldsAnotherReasonSwapsThemInOneWrite(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        hostCommand(context, "hold-starts", "lock");

        assertThat(answer(hostCommand(context, "release-starts", "lock", "--hold", "down")))
                .isEqualTo(Map.of("reasons", List.of("down"), "changed", true));
        assertThat(new StartsHolds(context).host().reasons()).containsExactly("down");
    }

    // Harm: the event log says the hold was lifted while it still holds.
    @Test
    void takingOneOfTwoReasonsIsNoLiftInTheEventLog(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        hostCommand(context, "hold-starts", "lock", "down");

        hostCommand(context, "release-starts", "down");

        final List<Map<String, Object>> events = EventLog.of(context).entries(null);
        assertThat(events)
                .as("no lift while a reason is left")
                .noneMatch(entry -> "starts-lifted".equals(entry.get("kind")));
        assertThat(events)
                .filteredOn(entry -> "starts-held".equals(entry.get("kind")))
                .last()
                .satisfies(
                        entry ->
                                assertThat(String.valueOf(entry.get("detail")))
                                        .endsWith("reasons lock"));
    }

    // Harm: the host's admission lets go the person's own emergency hold.
    @Test
    void anAdmissionsReleaseLeavesTheEmergencyHold(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final StartsHolds.Hold emergency = new TaskPanic(context).panic(false, "cli").hold();
        hostCommand(context, "hold-starts", "lock");

        assertThat(answer(hostCommand(context, "release-starts", "lock")))
                .isEqualTo(Map.of("reasons", List.of(), "changed", true));

        assertThat(new StartsHolds(context).holds())
                .as("the host's hold goes and the person's emergency hold stays")
                .containsExactly(emergency);
    }

    // Harm: a person lifts the hold the host set while it locks them.
    @Test
    void noPersonLiftsTheHostsHold(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        hostCommand(context, "hold-starts", "lock");
        final StartsHolds.Hold hold = new StartsHolds(context).host();

        assertThat(new StartsHolds(context).lift(StartsHolds.HOST, hold.id(), "person:cli"))
                .isEqualTo(StartsHolds.Lifted.NOT_LIFTABLE);
        assertThat(new StartsHolds(context).host()).as("the hold stands").isEqualTo(hold);
    }

    // Harm: a damaged hold reads as none and lets every start go.
    @Test
    void aHoldThatDoesNotReadStandsAndIsNotChanged(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path file = context.paths().tasks().startsHost();
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"reasons\": [\"lock\"", StandardCharsets.UTF_8);

        assertThat(new StartsHolds(context).holds())
                .as("unreadable is held, named by a digest")
                .singleElement()
                .satisfies(
                        hold -> {
                            assertThat(hold.kind()).isEqualTo(StartsHolds.HOST);
                            assertThat(hold.id()).startsWith("unreadable-");
                        });
        final Answer release = hostCommand(context, "release-starts", "lock");
        assertThat(release.code()).as(release.err()).isEqualTo(70);
        assertThat(release.err()).contains("does not read");
        assertThat(Files.readString(file))
                .as("the file is left")
                .isEqualTo("{\"reasons\": [\"lock\"");
    }

    // Harm: the host's step waits forever on a lock an account process holds.
    @Test
    void aStepWhoseLockIsHeldFailsWithinItsDeadline(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path file = context.paths().tasks().startsHost();
        final Path lock = file.resolveSibling(file.getFileName() + ".lock");
        final CountDownLatch held = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(1);
        final Thread holder =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        FileLocks.holding(
                                                lock,
                                                () -> {
                                                    held.countDown();
                                                    try {
                                                        done.await();
                                                    } catch (InterruptedException ex) {
                                                        Thread.currentThread().interrupt();
                                                    }
                                                    return Boolean.TRUE;
                                                });
                                    } catch (IOException ex) {
                                        held.countDown();
                                    }
                                });
        try {
            held.await();
            final long start = System.nanoTime();
            final Answer answer = hostCommand(context, "hold-starts", "lock");
            final long seconds = (System.nanoTime() - start) / 1_000_000_000L;

            assertThat(answer.code()).as(answer.err()).isEqualTo(70);
            assertThat(answer.err()).contains("locked by another process");
            assertThat(seconds).as("it gave up within its deadline").isLessThan(30);
        } finally {
            done.countDown();
            holder.join(5000);
        }
        assertThat(file).as("nothing was written").doesNotExist();
    }

    // Harm: the host's program cannot read a hold without porelod and misjudges the person.
    @Test
    void theTaskListAnswersTheHostsHoldWithNoDaemon(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        hostCommand(context, "hold-starts", "down");
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();

        final int code = command(new TaskListCommand(), context, out, err, "--json");

        assertThat(code).as(err.toString()).isZero();
        final Object listed = Json.parseExact(out.toString().strip());
        assertThat(listed)
                .isInstanceOfSatisfying(
                        Map.class,
                        map -> {
                            assertThat(map.get("tasks")).isEqualTo(List.of());
                            assertThat(map.get("startsHeld"))
                                    .asInstanceOf(
                                            org.assertj.core.api.InstanceOfAssertFactories.LIST)
                                    .singleElement()
                                    .isInstanceOfSatisfying(
                                            Map.class,
                                            hold -> {
                                                assertThat(hold.get("kind")).isEqualTo("host");
                                                assertThat(hold.get("by"))
                                                        .isEqualTo("host:porelo-host");
                                                assertThat(hold.get("reasons"))
                                                        .isEqualTo(List.of("down"));
                                                assertThat(hold.get("since"))
                                                        .asString()
                                                        .isNotEmpty();
                                                assertThat(hold.get("id"))
                                                        .asString()
                                                        .startsWith("host-");
                                            });
                        });
    }

    private record Answer(int code, String out, String err) {}

    private static Object answer(final Answer answer) {
        assertThat(answer.code()).as(answer.err()).isZero();
        return Json.parseExact(answer.out().strip());
    }

    private static Answer hostCommand(final PoreloContext context, final String... arguments) {
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final Object command =
                arguments[0].equals("hold-starts")
                        ? new HostStartsCommands.Hold()
                        : new HostStartsCommands.Release();
        final String[] rest = java.util.Arrays.copyOfRange(arguments, 1, arguments.length);
        final int code = command(command, context, out, err, rest);
        return new Answer(code, out.toString(), err.toString());
    }

    private static int command(
            final Object command,
            final PoreloContext context,
            final StringWriter out,
            final StringWriter err,
            final String... arguments) {
        if (command instanceof org.fuin.porelo.app.base.PoreloFactory.ContextAware aware) {
            aware.setContext(context);
        }
        final CommandLine line = new CommandLine(command);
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
