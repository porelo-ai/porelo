package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.TaskProcessFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests for {@link TaskPortCommand} up to where a forward would start its relay in the task: a
 * second forward of a port is refused while the first holds its lock, a forward killed before its
 * close is journaled closed and cleared by the next one, a name that leaves the runtime directory
 * is refused before any path is built, and {@code --stop} with nothing forwarded says so.
 *
 * <p>No task runs here: the machine's podman answers nothing, so a forward that gets past its
 * checks finds the task not running and ends there, without binding a port or starting a relay.
 */
class TaskPortCommandTest {

    @Test
    void aPortRelayNeverEntersAReusedPid() {
        final var process = new org.fuin.porelo.runtime.container.TaskPid(42, 1L);
        final var processes = new TaskProcessFixture(process, () -> false);
        final var command = new TaskPortCommand();
        final var fixed = processes.on(context);
        command.setContext(fixed);
        final List<Long> entered = new java.util.ArrayList<>();
        command.namespace =
                (entry, arguments) ->
                        entry.enter(
                                pid -> {
                                    entered.add(pid);
                                    return held();
                                });

        assertThatThrownBy(
                        () ->
                                command.startRelay(
                                        processes.entry(fixed),
                                        List.of("relay"),
                                        dir.resolve("port.log")))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no longer");
        assertThat(entered).isEmpty();
        assertThat(processes.calls).containsExactly("ask");
    }

    @Test
    void aPortRelayEntersTheHeldProcess() throws Exception {
        final var process = new org.fuin.porelo.runtime.container.TaskPid(42, 1L);
        final var processes = new TaskProcessFixture(process, () -> true);
        final var command = new TaskPortCommand();
        final var fixed = processes.on(context);
        command.setContext(fixed);
        final List<Long> entered = new java.util.ArrayList<>();
        command.namespace =
                (entry, arguments) ->
                        entry.enter(
                                pid -> {
                                    entered.add(pid);
                                    return held();
                                });

        assertThat(
                        command.startRelay(
                                        processes.entry(fixed),
                                        List.of("relay"),
                                        dir.resolve("port.log"))
                                .waitFor())
                .isZero();
        assertThat(entered).containsExactly(42L);
        assertThat(processes.calls)
                .as("asked before and once it joined")
                .containsExactly("ask", "ask");
        assertThat(Files.readString(dir.resolve("port.log"))).contains("released");
    }

    @Test
    void aPortRelayWhoseRunEndedOnceItJoinedIsEndedBeforeItBindsAnything() throws Exception {
        final var process = new org.fuin.porelo.runtime.container.TaskPid(42, 1L);
        final java.util.concurrent.atomic.AtomicInteger asked =
                new java.util.concurrent.atomic.AtomicInteger();
        final var processes = new TaskProcessFixture(process, () -> asked.getAndIncrement() == 0);
        final var command = new TaskPortCommand();
        final var fixed = processes.on(context);
        command.setContext(fixed);
        command.namespace = (entry, arguments) -> entry.enter(pid -> held());

        assertThatThrownBy(
                        () ->
                                command.startRelay(
                                        processes.entry(fixed),
                                        List.of("relay"),
                                        dir.resolve("port.log")))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("was not released")
                .hasMessageContaining("ended or is another run");
        assertThat(Files.readString(dir.resolve("port.log"))).doesNotContain("released");
        assertThat(processes.calls).containsExactly("ask", "ask");
    }

    /** A task half that says it joined, and says it was released only when it is. */
    private static List<String> held() {
        return List.of(
                "sh",
                "-c",
                "printf '%s\\n' \""
                        + org.fuin.porelo.shield.JoinGate.JOINED
                        + "\"; read -r go; [ \"$go\" = "
                        + org.fuin.porelo.shield.JoinGate.RELEASE
                        + " ] || exit 69; echo released");
    }

    private static final String CONTAINER = "porelo-default_birch";

    @TempDir Path dir;

    private PoreloContext context;

    private Path state;

    /** What a run said and how it ended. */
    private record Ran(int code, String out, String err) {}

    @BeforeEach
    void machine() throws IOException {
        context = machine(dir.resolve("run"));
        state = Files.createDirectories(context.paths().tasks().containerState(CONTAINER));
    }

    private PoreloContext machine(final Path runtime) {
        final Path machine = dir.resolve("machine");
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> machine.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> machine.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> machine.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> runtime.toString();
                                    default -> null;
                                },
                        machine);
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, machine.resolve("bin")),
                        args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private Ran run(final PoreloContext on, final String... arguments) {
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final CommandLine line =
                PoreloCli.commandLine(on)
                        .setOut(new PrintWriter(out, true))
                        .setErr(new PrintWriter(err, true));
        final int code = line.execute(arguments);
        return new Ran(code, out.toString(), err.toString());
    }

    /** Every file under a directory with what it holds, to show a run left it as it was. */
    private static Map<String, String> files(final Path root) throws IOException {
        final Map<String, String> found = new TreeMap<>();
        if (!Files.exists(root)) {
            return found;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (final Path path : paths.toList()) {
                found.put(
                        root.relativize(path).toString(),
                        Files.isRegularFile(path)
                                ? Files.readString(path, StandardCharsets.UTF_8)
                                : "directory");
            }
        }
        return found;
    }

    private Path leftOverSocket() throws IOException {
        final Path directory =
                Files.createDirectory(
                        state.resolve("port-8080"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        return Files.writeString(directory.resolve("relay.sock"), "marker");
    }

    @Test
    void refusesASecondForwardWhileTheFirstHoldsTheLockAndTouchesNothing() throws IOException {
        leftOverSocket();
        try (FileChannel first =
                        FileChannel.open(
                                TaskPortCommand.lockFile(state, 8080),
                                StandardOpenOption.CREATE,
                                StandardOpenOption.WRITE);
                FileLock held = first.lock()) {
            final Map<String, String> before = files(state);

            final Ran second = run(context, "task", "port", CONTAINER, "8080");

            assertThat(second.code()).isEqualTo(69);
            assertThat(second.err())
                    .contains("port 8080 of " + CONTAINER + " is already forwarded")
                    .contains("'porelo task port " + CONTAINER + " 8080 --stop' ends it");
            assertThat(files(state))
                    .as("the socket and the records are the first forward's own")
                    .isEqualTo(before);
            assertThat(context.paths().portJournal()).as("nothing journaled").doesNotExist();
        }
    }

    @Test
    void namesTheProcessThatHoldsTheForward() throws IOException {
        org.fuin.porelo.wire.HelperPid.record(TaskPortCommand.hostRecord(state, 8080));
        try (FileChannel first =
                        FileChannel.open(
                                TaskPortCommand.lockFile(state, 8080),
                                StandardOpenOption.CREATE,
                                StandardOpenOption.WRITE);
                FileLock held = first.lock()) {
            assertThat(run(context, "task", "port", CONTAINER, "8080").err())
                    .contains("is already forwarded, by process " + ProcessHandle.current().pid());
        }
    }

    @Test
    void journalsTheCloseOfAForwardThatWasKilledAndClearsWhatItLeft() throws IOException {
        // A host's half that was killed: its pid names this process, its start another boot.
        final long pid = ProcessHandle.current().pid();
        final String killed = "pid=" + pid + " started=00000000-0000-0000-0000-000000000000/1";
        final Path journal = context.paths().portJournal();
        PortForward.journal(
                journal,
                PortForward.line(
                        "opened", CONTAINER, 8080, "127.0.0.1:18080", killed, "task port"));
        final Path socket = leftOverSocket();
        Files.writeString(TaskPortCommand.hostRecord(state, 8080), pid + " 1");
        Files.writeString(TaskPortCommand.taskRecord(state, 8080), pid + " 1");

        // A task Porelo holds no container id for has no run: what ends the forward there.
        final PoreloContext machine = context.recognizingTasks();
        final Ran next = run(machine, "task", "port", CONTAINER, "8080");

        assertThat(next.err()).as("it got as far as the task").contains("is not running");
        assertThat(Files.readAllLines(journal))
                .hasSize(2)
                .last()
                .satisfies(
                        line ->
                                assertThat(line)
                                        .contains(" closed ")
                                        .contains(" task=" + CONTAINER + " task-port=8080 ")
                                        .contains(" local=127.0.0.1:18080 " + killed + " ")
                                        .endsWith(" via=lost"));
        assertThat(socket.getParent()).as("its socket's directory is cleared").doesNotExist();
        assertThat(TaskPortCommand.hostRecord(state, 8080)).doesNotExist();
        assertThat(TaskPortCommand.taskRecord(state, 8080)).doesNotExist();

        run(machine, "task", "port", CONTAINER, "8080");
        assertThat(Files.readAllLines(journal)).as("closed once, not again").hasSize(2);
    }

    @Test
    void aTaskPoreloHoldsNoContainerIdForIsNotRunning() {
        // Asked of the runtime by the recorded id alone: without one, the task is not running.
        final Ran ran = run(context.recognizingTasks(), "task", "port", CONTAINER, "8080");

        assertThat(ran.code()).as("said: %s", ran.err()).isEqualTo(69);
        assertThat(ran.err()).contains(CONTAINER + " is not running");
    }

    @Test
    void aRuntimeThatCannotBeAskedIsSaidSoRatherThanCallTheTaskStopped() {
        final var runtime = new org.fuin.porelo.runtime.recording.RecordingRuntime();
        final var task =
                new org.fuin.porelo.runtime.recording.RecordingRuntime.Task(
                        CONTAINER, "a".repeat(64));
        task.running = true;
        runtime.state().tasks.put(CONTAINER, task);
        runtime.state().refusing.put("markOf", "runtime is offline");

        final Ran ran =
                run(context.withRuntimes(settings -> runtime), "task", "port", CONTAINER, "8080");

        assertThat(ran.code()).as("said: %s", ran.err()).isEqualTo(69);
        assertThat(ran.err())
                .contains("could not be asked of the runtime")
                .contains("runtime is offline")
                .doesNotContain("is not running");
    }

    @Test
    void aRuntimeWithoutTheProcessRoleRefusesTheForwardBeforeItsLockOrRecordsAreTouched()
            throws IOException {
        final var runtime = org.fuin.porelo.runtime.recording.LackingRuntime.withoutProcesses();
        final var task =
                new org.fuin.porelo.runtime.recording.RecordingRuntime.Task(
                        CONTAINER, "a".repeat(64));
        task.running = true;
        runtime.state().tasks.put(CONTAINER, task);
        final Path socket = leftOverSocket();
        final Map<String, String> before = files(state);

        final Ran ran =
                run(context.withRuntimes(settings -> runtime), "task", "port", CONTAINER, "8080");

        assertThat(ran.code()).as("said: %s", ran.err()).isEqualTo(69);
        assertThat(ran.err())
                .isEqualTo(
                        "porelo: no forward of port 8080 was opened, since a forward into a task"
                                + " needs the container runtime's process role, which this"
                                + " machine's runtime does not have: its tasks do not run as"
                                + " processes of this machine\n");
        assertThat(files(state)).as("no lock, record or socket made or cleared").isEqualTo(before);
        assertThat(socket).as("the earlier socket is left").exists();
        assertThat(context.paths().portJournal()).as("nothing journaled").doesNotExist();
        assertThat(runtime.state().asked)
                .as("only the task's name looked up, nothing of its run asked")
                .containsExactly("taskCandidates");
    }

    private static final String ID = "a".repeat(64);

    private static org.fuin.porelo.runtime.recording.RecordingRuntime.Task gvisorTask(
            final org.fuin.porelo.runtime.recording.RecordingRuntime runtime) {
        final var task = new org.fuin.porelo.runtime.recording.RecordingRuntime.Task(CONTAINER, ID);
        task.running = true;
        task.labels.put("org.fuin.porelo.runtime", "gvisor");
        runtime.state().tasks.put(CONTAINER, task);
        return task;
    }

    /** A forward that runs on a thread of its own, on any free port. */
    private final class Forward {

        private final StringWriter out = new StringWriter();

        private final StringWriter err = new StringWriter();

        private final java.util.concurrent.CompletableFuture<Integer> code =
                new java.util.concurrent.CompletableFuture<>();

        private Forward(final org.fuin.porelo.runtime.recording.RecordingRuntime runtime) {
            final CommandLine line =
                    PoreloCli.commandLine(context.withRuntimes(settings -> runtime))
                            .setOut(new PrintWriter(out, true))
                            .setErr(new PrintWriter(err, true));
            Thread.ofPlatform()
                    .daemon(true)
                    .start(
                            () ->
                                    code.complete(
                                            line.execute(
                                                    "task", "port", CONTAINER, "8080", "--local",
                                                    "0")));
        }

        private InetSocketAddress address() throws Exception {
            final var shown = java.util.regex.Pattern.compile("http://127\\.0\\.0\\.1:(\\d+)");
            final long until = System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
            while (System.nanoTime() < until && !code.isDone()) {
                final var found = shown.matcher(out.toString());
                if (found.find()) {
                    return new InetSocketAddress(
                            InetAddress.ofLiteral("127.0.0.1"), Integer.parseInt(found.group(1)));
                }
                Thread.sleep(20);
            }
            throw new AssertionError("no address was shown; said: " + err);
        }

        private int ended() throws Exception {
            return code.get(20, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    // Harm: a forward of a gVisor task enters a namespace that leads nowhere, or reaches the task
    // by a name another container can have.
    @Test
    void aGvisorTasksPortIsCarriedByAProgramInTheContainerOfItsIdForEachConnection()
            throws Exception {
        final var runtime = new org.fuin.porelo.runtime.recording.RecordingRuntime();
        final var task = gvisorTask(runtime);
        final Forward forward = new Forward(runtime);

        for (final String word : List.of("one", "two")) {
            try (java.net.Socket client = new java.net.Socket()) {
                client.connect(forward.address(), 5_000);
                client.setSoTimeout(10_000);
                client.getOutputStream().write(word.getBytes(StandardCharsets.US_ASCII));
                client.shutdownOutput();
                assertThat(client.getInputStream().readAllBytes()).asString().isEqualTo(word);
            }
        }

        assertThat(state.resolve("port-8080")).as("no half in the task's network").doesNotExist();
        assertThat(TaskPortCommand.taskRecord(state, 8080)).doesNotExist();
        assertThat(List.copyOf(runtime.state().asked))
                .filteredOn(asked -> asked.startsWith("relay "))
                .containsExactly("relay " + ID, "relay " + ID);
        final List<String> carrying =
                PortPrograms.carrying(8080, org.fuin.porelo.wire.LimitFactors.DEFAULT);
        assertThat(List.copyOf(task.runs))
                .filteredOn(ran -> ran.command().equals(carrying))
                .hasSize(2)
                .allSatisfy(ran -> assertThat(ran.user()).isEqualTo("agent"));

        task.running = false;
        assertThat(forward.ended()).isEqualTo(70);
    }

    // Harm: a person looks at an address that answers nothing, and nothing says why.
    @Test
    void aGvisorTasksForwardEndsWithItsRunWhileNoConnectionIsOpen() throws Exception {
        final var runtime = new org.fuin.porelo.runtime.recording.RecordingRuntime();
        final var task = gvisorTask(runtime);
        final Forward forward = new Forward(runtime);
        forward.address();

        // Started anew: the same container, and another run.
        task.started++;

        assertThat(forward.ended()).isEqualTo(70);
        assertThat(forward.err.toString())
                .contains(CONTAINER + " was stopped or runs anew, and the forward of port 8080");
        assertThat(Files.readAllLines(context.paths().portJournal()))
                .hasSize(2)
                .last()
                .asString()
                .contains(" closed ")
                .endsWith(" via=task-ended");
        assertThat(TaskPortCommand.hostRecord(state, 8080)).doesNotExist();
    }

    @Test
    void aRuntimeThatDoesNotAnswerIsNotTakenForAStoppedGvisorTask() throws Exception {
        final var runtime = new org.fuin.porelo.runtime.recording.RecordingRuntime();
        final var task = gvisorTask(runtime);
        final Forward forward = new Forward(runtime);
        forward.address();

        runtime.state().refusing.put("ask", "runtime is offline");
        task.running = false;

        assertThatThrownBy(() -> forward.code.get(1, java.util.concurrent.TimeUnit.SECONDS))
                .as("the forward is held until the runtime says the run is over")
                .isInstanceOf(java.util.concurrent.TimeoutException.class);
        runtime.state().refusing.remove("ask");
        assertThat(forward.ended()).isEqualTo(70);
    }

    @Test
    void aRuntimeThatStartsNoCommandInAGvisorTaskIsNamedAsTheReasonForTheRefusal()
            throws Exception {
        final var runtime = new org.fuin.porelo.runtime.recording.RecordingRuntime();
        gvisorTask(runtime);
        runtime.state().refusing.put("askAsRun", "the runtime starts no command\u001b[2J in it");

        // On a thread of its own: one that is not refused would be held for good.
        final Forward forward = new Forward(runtime);

        assertThat(forward.ended()).isEqualTo(69);
        assertThat(forward.err.toString())
                .contains(
                        "no forward of port 8080 was opened: the runtime starts no command?[2J in it");
        assertThat(context.paths().portJournal()).as("nothing journaled").doesNotExist();
    }

    @Test
    void aGvisorTaskWithoutTheProgramThatCarriesIsRefusedByItsName() throws Exception {
        final var runtime = new org.fuin.porelo.runtime.recording.RecordingRuntime();
        gvisorTask(runtime)
                .answers
                .put(
                        "/bin/sh",
                        new org.fuin.porelo.runtime.recording.RecordingRuntime.Reply(1, ""));

        // On a thread of its own: one that is not refused would be held for good.
        final Forward forward = new Forward(runtime);

        assertThat(forward.ended()).isEqualTo(69);
        assertThat(forward.err.toString()).contains(CONTAINER + " has no /usr/bin/socat");
    }

    @Test
    void leavesTheSocketOfARelayThatStillRunsInTheTask() throws IOException {
        final Path socket = leftOverSocket();
        org.fuin.porelo.wire.HelperPid.record(TaskPortCommand.taskRecord(state, 8080));

        final Ran next = run(context, "task", "port", CONTAINER, "8080");

        assertThat(next.code()).isEqualTo(69);
        assertThat(next.err())
                .contains(
                        "a relay of an earlier forward of port 8080 still runs in "
                                + CONTAINER
                                + ", process "
                                + ProcessHandle.current().pid());
        assertThat(socket).hasContent("marker");
    }

    @Test
    void refusesANameThatLeavesTheRuntimeDirectoryBeforeBuildingAPath() throws IOException {
        final Map<String, String> before = files(dir.resolve("run"));

        final Ran ran = run(context, "task", "port", "porelo-../x", "8080");

        assertThat(ran.code()).isEqualTo(64);
        assertThat(ran.err()).contains("'porelo-../x' is not a task of this machine");
        assertThat(files(dir.resolve("run"))).isEqualTo(before);
    }

    @Test
    void refusesASocketPathLongerThanASocketHolds() throws IOException {
        final PoreloContext deep = machine(dir.resolve("run").resolve("r".repeat(100)));
        Files.createDirectories(deep.paths().tasks().containerState(CONTAINER));

        final Ran ran = run(deep, "task", "port", CONTAINER, "8080");

        assertThat(ran.code()).isEqualTo(69);
        assertThat(ran.err()).contains("relay.sock is ").contains("a Unix socket's path holds 107");
    }

    @Test
    void stopSaysSoWhenNothingIsForwarded() {
        final Ran ran = run(context, "task", "port", CONTAINER, "8080", "--stop");

        assertThat(ran.code()).isZero();
        assertThat(ran.out())
                .contains("No forward of port 8080 of " + CONTAINER + "; nothing to stop.");
    }

    @Test
    void takesTheTasksPortOnThisMachineUnlessItIsBelow1024() {
        assertThat(TaskPortCommand.localPort(null, 8080)).isEqualTo(8080);
        assertThat(TaskPortCommand.localPort(null, 80))
                .as("a system port of this machine is not asked for; any free one is")
                .isZero();
        assertThat(TaskPortCommand.localPort(18080, 80)).isEqualTo(18080);
        assertThat(TaskPortCommand.localPort(0, 8080)).isZero();
    }

    @Test
    void anOpenForwardWhoseHalfStillRunsIsNotClosedAsLost() throws IOException {
        final Path journal = context.paths().portJournal();
        final List<InetSocketAddress> ends =
                List.of(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 18080));
        PortForward.journal(
                journal, PortForward.line("opened", CONTAINER, 8080, ends, "task port"));

        assertThat(PortForward.unclosed(journal, CONTAINER, 8080))
                .singleElement()
                .satisfies(open -> assertThat(open.alive()).isTrue());
        assertThat(PortForward.closeLost(journal, CONTAINER, 8080)).isZero();
        assertThat(PortForward.unclosed(journal, CONTAINER, 8081)).isEmpty();

        PortForward.journal(journal, PortForward.line("closed", CONTAINER, 8080, ends, "signal"));
        assertThat(PortForward.unclosed(journal, CONTAINER, 8080))
                .as("its own close matches it by the half's identity")
                .isEmpty();
    }
}
