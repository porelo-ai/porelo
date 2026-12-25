package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.HelperStandIn;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm where it is wrong: what holds a running task's ports ended, and another account's program
 * takes one and answers the task, or is handed its gate's token.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class PortKeepingTest {

    private static final String TASK = StartRunPinTest.CONTAINER;

    private static final String ID = "a".repeat(64);

    private static final InetAddress LOOPBACK = InetAddress.ofLiteral("127.0.0.1");

    @TempDir Path dir;

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final RecordingRuntime.Task task = new RecordingRuntime.Task(TASK, ID);

    private final List<String> said = new ArrayList<>();

    private final List<Integer> ports = new ArrayList<>();

    private PoreloContext context;

    private Path state;

    private PortKeeping keeping;

    @BeforeEach
    void aRunningTaskWhoseKeeperEnded() throws IOException {
        context =
                StartRunPinTest.context(new FakeCommandRunner(), dir)
                        .withRuntimes(settings -> runtime);
        TaskIdentityFixture.running(context.paths(), TASK, "acme", "t1", ID);
        task.running = true;
        task.since = "2026-11-14T08:00:00Z";
        task.labels.put(Sidecar.PROJECT_LABEL, "acme");
        task.labels.put(Sidecar.CLASS_LABEL, "online");
        task.labels.put(Sidecar.TASK_LABEL, "t1");
        runtime.state().tasks.put(TASK, task);
        state = context.paths().tasks().containerState(TASK);
        try (ServerSocket resolver = new ServerSocket(0, 1, LOOPBACK);
                ServerSocket gate = new ServerSocket(0, 1, LOOPBACK)) {
            ports.add(resolver.getLocalPort());
            ports.add(gate.getLocalPort());
        }
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "ports",
                                        List.of(
                                                HelperStandIn.write(programs(), true).toString(),
                                                "--pid-file",
                                                pid().toString(),
                                                "--tcp",
                                                ports.get(0) + "," + ports.get(1),
                                                "--udp",
                                                String.valueOf(ports.get(0))),
                                        Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(state);
        Files.writeString(pid(), "999999999 1");
        keeping = new PortKeeping(context, said::add);
    }

    @AfterEach
    void endWhatWasStarted() throws Exception {
        keeping.close();
        HelperStandIn.stop(programs());
    }

    private Path programs() {
        return dir.resolve("programs");
    }

    private Path pid() {
        return state.resolve("ports.pid");
    }

    private static void bind(final int port) throws IOException {
        new ServerSocket(port, 1, LOOPBACK).close();
    }

    @Test
    void oneThatEndedIsStartedAgainOnceAndPorelodHoldsThePortsBesideIt() throws Exception {
        keeping.look(List.of(TASK));
        keeping.look(List.of(TASK));

        assertThat(HelperStandIn.started(programs())).isEqualTo(1);
        assertThat(task.running).isTrue();
        assertThat(said).singleElement().asString().contains(TASK, "started again");
        assertThat(ports)
                .allSatisfy(
                        port ->
                                assertThatThrownBy(() -> bind(port))
                                        .isInstanceOf(BindException.class));
    }

    @Test
    void aPortThatCannotBeHadBackStopsTheTaskAndTheOthersAreHeldUntilItIsSeenStopped()
            throws Exception {
        try (ServerSocket other = new ServerSocket(ports.get(1), 1, LOOPBACK)) {
            keeping.look(List.of(TASK));

            assertThat(task.running).isFalse();
            assertThat(HelperStandIn.started(programs())).isZero();
            assertThat(said)
                    .singleElement()
                    .asString()
                    .contains("stopped", "" + other.getLocalPort());
            assertThat(EventLog.of(context).entries(null))
                    .anySatisfy(
                            entry ->
                                    assertThat(entry.toString())
                                            .contains("stopped by porelod", "" + ports.get(1)));
            assertThatThrownBy(() -> bind(ports.get(0))).isInstanceOf(BindException.class);
        }

        keeping.only(List.of());
        bind(ports.get(0));
    }

    @Test
    void aTaskWhoseRecordOfItsPortsIsLostIsStopped() throws Exception {
        // Harm: taken for a task that holds none, it goes on with its ports open to anybody.
        Files.writeString(state.resolve(TaskHelpers.FILE), "{");

        keeping.look(List.of(TASK));

        assertThat(task.running).isFalse();
        assertThat(said).singleElement().asString().contains("does not read");
    }

    @Test
    void aTaskThatStoppedMeanwhileIsGivenNoKeeperNobodyWouldEnd() throws Exception {
        task.running = false;

        keeping.look(List.of(TASK));

        assertThat(HelperStandIn.started(programs())).isZero();
        assertThat(said).isEmpty();
    }

    @Test
    void aTaskSomebodyIsStoppingOrBringingBackIsLeftToThem() throws Exception {
        // Harm: a helper started beside a stop that already went through them, ended by nobody.
        try (var theirs = new TaskReservations(context).resume(TASK).orElseThrow()) {
            assertThat(theirs.attempt()).isNotBlank();
            java.util.concurrent.CompletableFuture.runAsync(() -> keeping.look(List.of(TASK)))
                    .get(60, java.util.concurrent.TimeUnit.SECONDS);
        }

        assertThat(HelperStandIn.started(programs())).isZero();
        assertThat(task.running).isTrue();
        assertThatThrownBy(() -> bind(ports.get(0))).isInstanceOf(BindException.class);
    }

    @Test
    void oneThatCannotComeUpIsNotWaitedForOnceItEnded() throws Exception {
        // Harm: porelod looks at no other task meanwhile.
        final Path program = programs().resolve("helper-stand-in");
        Files.writeString(program, "#!/bin/sh\nexit 1\n");
        final long begun = System.nanoTime();

        keeping.look(List.of(TASK));

        assertThat(java.time.Duration.ofNanos(System.nanoTime() - begun))
                .isLessThan(java.time.Duration.ofSeconds(15));
        assertThat(said).singleElement().asString().contains("did not come up again");
        assertThat(task.running).isTrue();
    }
}
