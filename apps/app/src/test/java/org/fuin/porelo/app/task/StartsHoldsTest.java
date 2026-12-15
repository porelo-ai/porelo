package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.process.MachineBoots;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins what keeps an account's unattended starts back after a restart of the host, and that a start
 * that runs an agent with nobody attached waits while it stands.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class StartsHoldsTest {

    private static final String BOOT = "11111111-2222-3333-4444-555555555555";

    private static final String OTHER = "66666666-7777-8888-9999-000000000000";

    private static final String CONTAINER = StartRunPinTest.CONTAINER;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    /** A machine whose boot id, PID 1 and boot time the test sets. */
    private static final class Machine {

        private final Map<Path, String> files = new HashMap<>();

        Machine(final String boot, final long initStart) {
            booted(boot, initStart);
        }

        Machine booted(final String boot, final long initStart) {
            files.put(Path.of("/proc/sys/kernel/random/boot_id"), boot + "\n");
            files.put(
                    Path.of("/proc/1/stat"),
                    "1 (systemd) S 0 1 1 0 -1 4194560 0 0 0 0 0 0 0 0 20 0 1 0 "
                            + initStart
                            + " 0 0");
            files.put(Path.of("/proc/stat"), "cpu  1 2 3\nbtime 1767225600\n");
            return this;
        }

        Machine hidingInit() {
            files.remove(Path.of("/proc/1/stat"));
            return this;
        }

        MachineBoots boots() {
            return new MachineBoots(
                    path -> {
                        final String text = files.get(path);
                        if (text == null) {
                            throw new NoSuchFileException(path.toString());
                        }
                        return text;
                    });
        }
    }

    /** Keeps how a start ended. */
    private static final class Said implements StartNotices {

        private final List<StartResult> ended = new ArrayList<>();

        @Override
        public void notice(final Notice notice) {}

        @Override
        public void ended(final StartResult result) {
            ended.add(result);
        }
    }

    @Test
    void noRecordYetIsWrittenAndHoldsNothingAndTheSameBootStaysFree(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Machine machine = new Machine(BOOT, 40);

        assertThat(new StartsHolds(context, machine.boots()).holds()).isEmpty();
        assertThat(context.paths().tasks().startsLetGo()).exists();
        assertThat(new StartsHolds(context, machine.boots()).holds())
                .as("a restarted porelod or service manager on the same boot holds nothing")
                .isEmpty();
    }

    @Test
    void anotherBootHoldsWithItsIdAndTheHostsStart(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Machine machine = new Machine(BOOT, 40);
        new StartsHolds(context, machine.boots()).holds();

        machine.booted(OTHER, 41);
        final List<StartsHolds.Hold> holds = new StartsHolds(context, machine.boots()).holds();

        assertThat(holds)
                .singleElement()
                .satisfies(
                        hold -> {
                            assertThat(hold.kind()).isEqualTo(StartsHolds.RESTART);
                            assertThat(hold.id()).isEqualTo(OTHER + "/41");
                            assertThat(hold.by()).isNull();
                        });
    }

    @Test
    void theSameBootIdWithAnotherStartOfInitHolds(@TempDir Path dir) throws Exception {
        // A WSL distribution shut down and started again keeps the kernel's boot id.
        final PoreloContext context = context(dir);
        final Machine machine = new Machine(BOOT, 40);
        new StartsHolds(context, machine.boots()).holds();

        machine.booted(BOOT, 9000);

        assertThat(new StartsHolds(context, machine.boots()).holds()).hasSize(1);
    }

    @Test
    void aRecordThatDoesNotReadHolds(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path file = context.paths().tasks().startsLetGo();
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{not json");

        assertThat(new StartsHolds(context, new Machine(BOOT, 40).boots()).holds()).hasSize(1);
    }

    @Test
    void aBootIdAloneWherePidOneIsHiddenIsKeptAndCompared(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Machine machine = new Machine(BOOT, 40).hidingInit();
        new StartsHolds(context, machine.boots()).holds();

        assertThat(new StartsHolds(context, machine.boots()).holds()).isEmpty();
        machine.booted(OTHER, 0).hidingInit();
        assertThat(new StartsHolds(context, machine.boots()).holds())
                .singleElement()
                .extracting(StartsHolds.Hold::id)
                .isEqualTo(OTHER);
    }

    @Test
    void aLiftLetsTheAccountGoOnAndAnOldIdIsNotHeld(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Machine machine = new Machine(BOOT, 40);
        new StartsHolds(context, machine.boots()).holds();
        machine.booted(OTHER, 41);
        final String first = new StartsHolds(context, machine.boots()).holds().getFirst().id();

        // A second restart before the lift sets another hold; the first id no longer stands.
        machine.booted(BOOT, 42);
        final StartsHolds holds = new StartsHolds(context, machine.boots());
        assertThat(holds.lift(StartsHolds.RESTART, first, "test"))
                .isEqualTo(StartsHolds.Lifted.NOT_HELD);
        assertThat(holds.holds()).as("nothing was lifted").hasSize(1);

        final String second = holds.holds().getFirst().id();
        assertThat(holds.lift("other", second, "test")).isEqualTo(StartsHolds.Lifted.NOT_LIFTABLE);
        assertThat(holds.lift(StartsHolds.RESTART, second, "test"))
                .isEqualTo(StartsHolds.Lifted.LIFTED);
        assertThat(holds.holds()).isEmpty();
        assertThat(holds.lift(StartsHolds.RESTART, second, "test"))
                .as("a second lift of the same hold")
                .isEqualTo(StartsHolds.Lifted.NOT_HELD);
    }

    @Test
    void theHostsHoldNamesItsReasonsAndThatNoPersonLiftsIt(@TempDir Path dir) throws Exception {
        final StartsHolds.Hold host =
                new StartsHolds.Hold(
                        StartsHolds.HOST,
                        "host-1",
                        "2026-12-10T08:00:00Z",
                        "host:porelo-host",
                        List.of("lock", "down"));

        assertThat(StartsHolds.said(List.of(host)))
                .isEqualTo(
                        "starts of this account are held by the host (lock, down); nothing was"
                                + " made; the host's hold is lifted only by the host's"
                                + " administration; the host is being taken down; starts go on"
                                + " after its up");
        assertThat(host.asMap())
                .containsEntry("kind", StartsHolds.HOST)
                .containsEntry("by", "host:porelo-host")
                .containsEntry("reasons", List.of("lock", "down"));
        assertThat(new StartsHolds(context(dir)).lift(StartsHolds.HOST, host.id(), "person:cli"))
                .isEqualTo(StartsHolds.Lifted.NOT_LIFTABLE);
    }

    @Test
    void anotherAccountsHoldStandsAfterTheLift(@TempDir Path dir) throws Exception {
        final PoreloContext mine = context(dir.resolve("mine"));
        final PoreloContext theirs = context(dir.resolve("theirs"));
        final Machine machine = new Machine(BOOT, 40);
        new StartsHolds(mine, machine.boots()).holds();
        new StartsHolds(theirs, machine.boots()).holds();
        machine.booted(OTHER, 41);

        final StartsHolds own = new StartsHolds(mine, machine.boots());
        own.lift(StartsHolds.RESTART, own.holds().getFirst().id(), "test");

        assertThat(own.holds()).isEmpty();
        assertThat(new StartsHolds(theirs, machine.boots()).holds()).hasSize(1);
    }

    @Test
    void aBootThatDoesNotReadHoldsEvenBeforeAnyRecordAndCannotBeLifted(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final MachineBoots unreadable =
                new MachineBoots(
                        path -> {
                            throw new NoSuchFileException(path.toString());
                        });
        final StartsHolds holds = new StartsHolds(context, unreadable);

        assertThat(holds.holds())
                .singleElement()
                .extracting(StartsHolds.Hold::id)
                .isEqualTo("unreadable");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> holds.lift(StartsHolds.RESTART, "unreadable", "test"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("cannot be read");
    }

    @Test
    void aStartOfPidOneThatIsNoWholeNumberHoldsWherePidOneIsHidden(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Path file = context.paths().tasks().startsLetGo();
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"boot\": \"" + BOOT + "\", \"initStart\": \"garbage\"}");

        assertThat(new StartsHolds(context, new Machine(BOOT, 0).hidingInit().boots()).holds())
                .hasSize(1);
    }

    @Test
    void aHoldIsWrittenToTheEventLogOnceEvenWhereTheRecordDoesNotRead(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Path file = context.paths().tasks().startsLetGo();
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{not json");
        final StartsHolds holds = new StartsHolds(context, new Machine(BOOT, 40).boots());

        for (int read = 0; read < 3; read++) {
            assertThat(holds.holds()).hasSize(1);
        }

        assertThat(org.fuin.porelo.app.base.EventLog.of(context).entries(null))
                .filteredOn(entry -> "starts-held".equals(entry.get("kind")))
                .hasSize(1);
    }

    @Test
    void readsAndLiftsFromManyThreadsAtOnceWaitForEachOther(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Machine machine = new Machine(BOOT, 40);
        new StartsHolds(context, machine.boots()).holds();
        machine.booted(OTHER, 41);
        final String id = new StartsHolds(context, machine.boots()).holds().getFirst().id();
        final java.util.concurrent.ExecutorService threads =
                java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            final List<java.util.concurrent.Future<Object>> done = new ArrayList<>();
            for (int each = 0; each < 32; each++) {
                final int which = each;
                done.add(
                        threads.submit(
                                () ->
                                        which % 4 == 0
                                                ? new StartsHolds(context, machine.boots())
                                                        .lift(StartsHolds.RESTART, id, "test")
                                                : new StartsHolds(context, machine.boots())
                                                        .holds()));
            }
            final List<Object> answers = new ArrayList<>();
            for (final java.util.concurrent.Future<Object> each : done) {
                answers.add(each.get());
            }
            assertThat(answers)
                    .as("one lift took the hold")
                    .filteredOn(StartsHolds.Lifted.LIFTED::equals)
                    .hasSize(1);
        } finally {
            threads.shutdownNow();
        }
    }

    @Test
    void aStoppedUnattendedTaskIsKnownForOneAfterARebootTookItsRuntimeDirectory(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Path saved = context.paths().tasks().taskRecord(CONTAINER);
        Files.createDirectories(saved);
        Files.writeString(
                saved.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\": 1, \"mode\": \""
                        + org.fuin.porelo.wire.TaskMode.UNATTENDED.wire()
                        + "\", \"startedAt\": \"2026-01-01T00:00:00Z\"}");

        assertThat(launcher(context, request(dir).build()).continuesFromInbox(CONTAINER))
                .as("only the saved copy is left")
                .isTrue();
    }

    @Test
    void aNewUnattendedStartIsHeldBeforeAnythingIsAsked(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        held(context);

        final TaskLaunch launch = launcher(context, request(dir).prompt("echo marker").build());

        assertThat(launch.heldBeforeAnything()).isTrue();
        assertThat(launch.startsHeld()).hasSize(1);
        assertThat(runner.lines())
                .as("nothing was asked of the runtime")
                .allMatch(line -> line.startsWith("logger "));
        assertThat(launcher(context, request(dir).build()).heldBeforeAnything())
                .as("an attended start")
                .isFalse();
    }

    @Test
    void theHostsStartIsReadFromTheKernelsCount(@TempDir Path dir) throws Exception {
        assertThat(new Machine(BOOT, 40).boots().bootedAt())
                .isEqualTo(java.time.Instant.parse("2026-01-01T00:00:00Z"));
    }

    @Test
    void aNewUnattendedStartIsRefusedBeforeAnythingIsMade(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        held(context);
        final Said said = new Said();

        final StartResult result =
                launcher(context, request(dir).prompt("echo marker").build())
                        .launch(said, running -> failedToStart());

        assertRefused(said, result, true);
        assertThat(runner.lines())
                .as("no container was made")
                .noneMatch(line -> line.contains("podman create") || line.contains("podman run"));
    }

    @Test
    void aNewUnattendedStartHeldSaysItsLinesAndEndsWith75(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        held(context);
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();

        final StartResult result =
                launcher(context, request(dir).prompt("echo marker").build())
                        .launch(
                                new PrintedNotices(
                                        new PrintWriter(out, true), new PrintWriter(err, true)),
                                running -> failedToStart());

        assertThat(result.exitCode()).isEqualTo(75);
        assertThat(
                        ("exit " + result.exitCode() + "\nerr:\n" + err + "out:\n" + out)
                                .replace(dir.toString(), "<dir>")
                                .replaceAll(" \\(\\d{4}-[^)]*\\)", " (<since>)"))
                .isEqualTo(
                        """
                        exit 75
                        err:
                        porelo: unattended starts of this account are held after a restart of the host (<since>); nothing was made, and 'porelo lift restart' lets them go on
                        porelo: nothing was created
                        out:
                        """);
    }

    @Test
    void anUnattendedRunIsHeldAtTheAgentRun(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        held(context);
        final Said said = new Said();

        final StartResult result =
                launcher(context, request(dir).prompt("echo marker").build())
                        .runAgent(TaskRunner.of(context), null, CONTAINER, Map.of(), said);

        assertRefused(said, result, false);
    }

    @Test
    void aTaskBroughtBackByItsInboxIsHeldAtTheAgentRun(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        held(context);
        final Said said = new Said();

        final StartResult result =
                launcher(context, request(dir).build()).runAgentFromInbox(CONTAINER, null, said);

        assertRefused(said, result, false);
    }

    @Test
    void withoutAHoldTheRunGoesOnToItsOwnChecks(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        new StartsHolds(context).holds();
        final Said said = new Said();

        final StartResult result =
                launcher(context, request(dir).build()).runAgentFromInbox(CONTAINER, null, said);

        assertThat(result)
                .isInstanceOfSatisfying(
                        StartResult.Refused.class,
                        refused ->
                                assertThat(refused.reason()).isEqualTo(StartRefusal.AGENT_MISSING));
    }

    @Test
    void anAttendedStartIsNotHeld(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        held(context);
        final Said said = new Said();

        final TaskLaunch launch = launcher(context, request(dir).build());
        final StartResult result = launch.launch(said, running -> 0);

        if (result instanceof StartResult.Refused refused) {
            assertThat(refused.reason())
                    .as("a start without a prompt runs no agent unattended")
                    .isNotEqualTo(StartRefusal.STARTS_HELD);
        }
        assertThat(launch.startsHeld()).isEmpty();
    }

    /** Keeps a boot of this account that is not the machine's own, as after a restart. */
    private static void held(final PoreloContext context) throws IOException {
        final Path file = context.paths().tasks().startsLetGo();
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"boot\": \"" + OTHER + "\", \"initStart\": 1}");
        assertThat(new StartsHolds(context).holds())
                .as("the machine's own boot differs")
                .hasSize(1);
    }

    private static void assertRefused(
            final Said said, final StartResult result, final boolean nothingCreated) {
        assertThat(result)
                .isInstanceOfSatisfying(
                        StartResult.Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(StartRefusal.STARTS_HELD);
                            assertThat(refused.exitCode()).isEqualTo(75);
                            assertThat(refused.nothingCreated()).isEqualTo(nothingCreated);
                            assertThat(refused.detail()).hasSize(1);
                            assertThat(
                                            refused.detail()
                                                    .getFirst()
                                                    .replaceAll(
                                                            " \\(\\d{4}-[^)]*\\)", " (<since>)"))
                                    .isEqualTo(
                                            "unattended starts of this account are held after a"
                                                    + " restart of the host (<since>); nothing was"
                                                    + " made, and 'porelo lift restart' lets them"
                                                    + " go on");
                        });
        assertThat(said.ended).as("the end is said once, as the result").containsExactly(result);
    }

    private static int failedToStart() {
        throw new AssertionError("a refused start must never be handed over");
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
