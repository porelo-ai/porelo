package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.HelperStandIn;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.TaskProcessFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.egress.RunningEgress;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.TestRuntimes;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.TaskPid;
import org.fuin.porelo.shield.recording.RecordingEnforcement;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.testing.RecordedHere;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Resuming a task: what is answered before anything starts, and the commands a resume starts. */
class TaskResumerTest {

    private static final String CONTAINER = "porelo-uc-shell-1";

    private static final String ID = "a1b2c3d4e5f6";

    private static final java.net.InetAddress LOOPBACK =
            java.net.InetAddress.ofLiteral("127.0.0.1");

    private final StoppingCommandRunner runner = new StoppingCommandRunner();

    @TempDir Path dir;

    /** A task of project {@code uc} in the given runtime state, recorded as a start records it. */
    private PoreloContext task(final String state) throws Exception {
        return task(state, org.fuin.porelo.runtime.TestRuntimes.HOLDING);
    }

    /**
     * As {@link #task(String)}, its network block probed by the given probe, and its loaded rules
     * always the ones its start recorded.
     */
    private PoreloContext task(
            final String state, final org.fuin.porelo.runtime.container.TaskNetwork network)
            throws Exception {
        return RulesLoadedAsPrepared.on(enforcedTask(state, network));
    }

    /** As {@link #task(String)} with the probe given, its block enforced by nftables. */
    private PoreloContext enforcedTask(
            final String state, final org.fuin.porelo.runtime.container.TaskNetwork network)
            throws Exception {
        return enforcedTask(state, org.fuin.porelo.runtime.TestRuntimes.probing(network));
    }

    /** As {@link #task(String)} over the runtime given, its block enforced by nftables. */
    private PoreloContext enforcedTask(
            final String state, final org.fuin.porelo.runtime.container.RuntimeFactory runtimes)
            throws Exception {
        return enforcedTask(state, runtimes, runner);
    }

    /**
     * As {@link #enforcedTask(String, org.fuin.porelo.runtime.container.RuntimeFactory)}, its
     * commands asked through {@code asked}.
     */
    private PoreloContext enforcedTask(
            final String state,
            final org.fuin.porelo.runtime.container.RuntimeFactory runtimes,
            final org.fuin.porelo.core.process.CommandRunner asked)
            throws Exception {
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
        runner.answering("ps", CONTAINER + "\t" + state + "\t\t\tuc\tguarded\t\t\t" + ID + "\n");
        runner.answering("{{.Id}}", ID);
        // No process, as podman answers for a container that is not running.
        runner.answering("{{.State.Pid}}", "0 a1b2c3d4e5f6");
        final PoreloContext context =
                new PoreloContext(asked, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(runtimes)
                        .recognizingTasks();
        Sidecar.recordId(context.paths().tasks().containerState(CONTAINER), ID);
        LegacyTaskFixture.record(context, CONTAINER, "uc", ID);
        Files.copy(
                context.paths().tasks().taskRecord(CONTAINER).resolve("sidecar.json"),
                context.paths().tasks().containerState(CONTAINER).resolve("sidecar.json"));
        Files.writeString(
                context.paths().tasks().containerState(CONTAINER).resolve("host-address"),
                "169.254.1.2");
        new TaskHelpers(List.of(services(context)))
                .writeTo(context.paths().tasks().containerState(CONTAINER));
        return context;
    }

    /** The runtime names a process of the task from now on, as it does once it came up. */
    private void comesUp() {
        runner.answering("{{.State.Pid}}", ProcessHandle.current().pid() + " a1b2c3d4e5f6");
    }

    /** The task's resolver and proxy as its start recorded it, on ports nothing listens on. */
    private TaskHelpers.Helper services(final PoreloContext context) throws Exception {
        return services(context, 0);
    }

    /** As {@link #services(PoreloContext)}, with the port of its proxy for https given. */
    private TaskHelpers.Helper services(final PoreloContext context, final int https)
            throws Exception {
        final List<Integer> free = new java.util.ArrayList<>();
        try (java.net.ServerSocket one = new java.net.ServerSocket(0, 1, LOOPBACK);
                java.net.ServerSocket two = new java.net.ServerSocket(0, 1, LOOPBACK);
                java.net.ServerSocket three = new java.net.ServerSocket(0, 1, LOOPBACK);
                java.net.ServerSocket four = new java.net.ServerSocket(0, 1, LOOPBACK)) {
            free.add(one.getLocalPort());
            free.add(two.getLocalPort());
            free.add(three.getLocalPort());
            free.add(four.getLocalPort());
        }
        return new TaskHelpers.Helper(
                "egress",
                List.of(
                        HelperStandIn.write(network(), true).toString(),
                        "--pid-file",
                        context.paths()
                                .tasks()
                                .containerState(CONTAINER)
                                .resolve("egress.pid")
                                .toString(),
                        "--resolver-port",
                        String.valueOf(free.get(0)),
                        "--lookup-port",
                        String.valueOf(free.get(3)),
                        "--http-port",
                        String.valueOf(free.get(1)),
                        "--https-port",
                        String.valueOf(https == 0 ? free.get(2) : https)),
                Map.of(),
                TaskHelpers.BEFORE);
    }

    /** Where the stand-ins of the task's resolver and proxy are. */
    private Path network() {
        return dir.resolve("network");
    }

    @org.junit.jupiter.api.AfterEach
    void endTheTasksResolverAndProxy() throws Exception {
        HelperStandIn.stop(network());
    }

    @Test
    void aRecordedProxyPortTakenMeanwhileRefusesTheResumeNamingItAndStartsNothing()
            throws Exception {
        // Harm: the task comes back with its firewall open to another program's port.
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        try (java.net.ServerSocket other = new java.net.ServerSocket(0, 1, LOOPBACK)) {
            new TaskHelpers(List.of(services(context, other.getLocalPort()))).writeTo(state);
            final Map<Path, String> stateBefore = contents(state);

            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.problems())
                    .singleElement()
                    .asString()
                    .contains("port " + other.getLocalPort(), "https proxy", "another program");
            assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
            assertThat(HelperStandIn.started(network())).as("no program started").isZero();
            assertThat(contents(state)).as("its state as it was").isEqualTo(stateBefore);
            assertThat(runner.lines()).noneMatch(line -> line.contains("podman start"));
        }
    }

    @Test
    void nothingElseStartsWhereTheTasksPortsCannotBeHeld() throws Exception {
        // Harm: the task comes back with ports that are anybody's once their helper ends.
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path program = dir.resolve("holds-nothing");
        Files.writeString(program, "#!/bin/sh\nexit 1\n");
        Files.setPosixFilePermissions(
                program, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final TaskHelpers.Helper services = services(context);
        final List<String> on = services.command();
        final TaskHelpers.Helper holder =
                new TaskHelpers.Helper(
                        "ports",
                        List.of(
                                program.toString(),
                                "--pid-file",
                                state.resolve("ports.pid").toString(),
                                "--tcp",
                                String.join(
                                        ",",
                                        on.get(on.indexOf("--resolver-port") + 1),
                                        on.get(on.indexOf("--lookup-port") + 1),
                                        on.get(on.indexOf("--http-port") + 1),
                                        on.get(on.indexOf("--https-port") + 1))),
                        Map.of(),
                        TaskHelpers.BEFORE);
        new TaskHelpers(List.of(services, holder)).writeTo(state);

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
        assertThat(resumed.problems()).anyMatch(said -> said.contains("ports did not come up"));
        assertThat(HelperStandIn.started(network())).as("its resolver and proxy").isZero();
        assertThat(runner.lines()).noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aPortTakenWhileTheTaskComesBackIsNamedAsSoonAsItsProgramEnded() throws Exception {
        // Harm: twenty seconds of nothing, and then no word of what is in the way.
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path begun = dir.resolve("begun");
        final Path bound = dir.resolve("bound");
        final Path program = dir.resolve("not-bound");
        Files.writeString(
                program,
                """
                #!/bin/sh
                : > '%s'
                while [ ! -e '%s' ]; do sleep 0.02; done
                exit 73
                """
                        .formatted(begun, bound));
        Files.setPosixFilePermissions(
                program, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final List<String> command = new java.util.ArrayList<>(services(context).command());
        command.set(0, program.toString());
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "egress", command, Map.of(), TaskHelpers.BEFORE)))
                .writeTo(state);
        final int port = Integer.parseInt(command.get(command.indexOf("--https-port") + 1));

        final var resuming =
                java.util.concurrent.CompletableFuture.supplyAsync(
                        () -> new TaskResumer(context).resume(CONTAINER));
        for (int i = 0; i < 500 && !Files.exists(begun); i++) {
            Thread.sleep(20);
        }
        final long ended;
        final TaskControl.Resumed resumed;
        try (java.net.ServerSocket other = new java.net.ServerSocket(port, 1, LOOPBACK)) {
            assertThat(other.isBound()).isTrue();
            ended = System.nanoTime();
            Files.createFile(bound);
            resumed = resuming.get(60, java.util.concurrent.TimeUnit.SECONDS);
        }

        assertThat(java.time.Duration.ofNanos(System.nanoTime() - ended))
                .as("no wait for one that ended: %s", resumed.problems())
                .isLessThan(java.time.Duration.ofSeconds(15));
        assertThat(resumed.problems())
                .singleElement()
                .asString()
                .contains("port " + port, "https proxy", "another program");
        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
    }

    @Test
    void whatWasGrantedToOrWithdrawnFromATaskStaysInForceAfterAResumeOnItsRecordedPorts()
            throws Exception {
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final List<String> recorded = TaskHelpers.readFrom(state).helpers().getFirst().command();
        org.fuin.porelo.wire.GrantedNames.add(state, "granted.example");
        org.fuin.porelo.wire.GrantedNames.withdraw(state, "declared.example");

        comesUp();
        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome())
                .as("%s", resumed.problems())
                .isEqualTo(TaskControl.Outcome.RESUMED);
        assertThat(HelperStandIn.started(network())).as("its resolver and proxy").isEqualTo(1);
        assertThat(TaskHelpers.readFrom(state).helpers().getFirst().command())
                .as("on the ports its firewall opens")
                .isEqualTo(recorded);
        final var names =
                new org.fuin.porelo.shield.NamePolicy(
                        List.of("declared.example", "other.example"),
                        List.of(),
                        List.of(),
                        () -> {
                            try {
                                return new org.fuin.porelo.shield.NamePolicy.Changes(
                                        org.fuin.porelo.wire.GrantedNames.all(state),
                                        org.fuin.porelo.wire.GrantedNames.withdrawn(state));
                            } catch (java.io.IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        });
        assertThat(names.of("granted.example"))
                .as("granted to the running task")
                .isEqualTo(org.fuin.porelo.shield.NamePolicy.Answer.REACHED);
        assertThat(names.of("declared.example"))
                .as("withdrawn from the running task")
                .isEqualTo(org.fuin.porelo.shield.NamePolicy.Answer.REFUSED);
        assertThat(names.of("other.example"))
                .as("declared, and never withdrawn")
                .isEqualTo(org.fuin.porelo.shield.NamePolicy.Answer.REACHED);
    }

    @Test
    void aTaskOfTheEarlierNetworkIsRefusedNamingTheWayToItsFilesAndStartsNothing()
            throws Exception {
        // Harm: a container whose hooks and rules are of another Porelo comes up half served.
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Sidecar now = Sidecar.readFrom(state.resolve("sidecar.json"));
        final String earlier =
                Files.readString(state.resolve("sidecar.json"))
                        .replaceAll(",?\\s*\"network\"\\s*:\\s*\"[^\"]*\"", "");
        Files.writeString(state.resolve("sidecar.json"), earlier);
        assertThat(now.network()).isEqualTo(Sidecar.NETWORK);
        assertThat(Sidecar.readFrom(state.resolve("sidecar.json")).network()).isNull();
        final Map<Path, String> stateBefore = contents(state);

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.problems())
                .singleElement()
                .asString()
                .contains("earlier form of its network", "podman cp " + CONTAINER + ":/workspace");
        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.GUARANTEE_MISSING);
        assertThat(HelperStandIn.started(network())).isZero();
        assertThat(contents(state)).as("its state as it was").isEqualTo(stateBefore);
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman start") || line.contains("podman rm"));
    }

    // Harm: a task comes back with another directory of the host than the one that was accepted.
    @Test
    void aTaskWhoseDirectoryOfTheHostCannotBeComparedStaysStopped() throws Exception {
        final PoreloContext context = task("Exited (0)");
        final String id = context.containers().poreloTasks().getFirst().id();
        final Path uses = context.paths().tasks().hostDirectories().resolve("uses");
        Files.createDirectories(uses);
        Files.writeString(uses.resolve(id + ".json"), "{");

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.GUARANTEE_MISSING);
        assertThat(resumed.problems())
                .singleElement()
                .asString()
                .contains("the directory of this host");
        assertThat(HelperStandIn.started(network())).as("no helper started").isZero();
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman start") || line.contains("podman rm"));
    }

    /** Gives the task a directory of this host, as its start did, and returns it. */
    private Path exchanged(final PoreloContext context) throws Exception {
        final Path shared = Files.createDirectory(dir.toRealPath().resolve("shared"));
        // Where podman does not say where its storage is, every directory stays closed.
        runner.answering("GraphRoot", dir.resolve("storage/overlay").toString());
        runner.answering("RunRoot", dir.resolve("running").toString());
        final var directories = org.fuin.porelo.app.taskstate.HostDirectories.of(context);
        try (var pinned = directories.open(shared.toString())) {
            pinned.take(231000, CONTAINER, java.time.Instant.EPOCH).made(ID);
        }
        return shared;
    }

    private void seenInside(final Path directory) throws Exception {
        runner.answering(
                "stat -c %d %i /porelo/exchange",
                Files.getAttribute(directory, "unix:dev")
                        + " "
                        + Files.getAttribute(directory, "unix:ino"));
    }

    // Harm: a stopped task never comes back, or its agent runs before its directory was compared.
    @Test
    void aTaskComesBackWithTheDirectoryOfTheHostItWasMadeWith() throws Exception {
        final PoreloContext context = task("Exited (0)");
        seenInside(exchanged(context));

        comesUp();
        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome())
                .as("%s", resumed.problems())
                .isEqualTo(TaskControl.Outcome.RESUMED);
        final List<String> lines = runner.lines();
        final int start = indexOf(lines, "podman start");
        assertThat(indexOf(lines, "/porelo/exchange"))
                .as("the first thing asked inside, right after the start: %s", lines)
                .isGreaterThan(start)
                .isEqualTo(
                        java.util.stream.IntStream.range(start, lines.size())
                                .filter(at -> lines.get(at).contains("podman exec"))
                                .findFirst()
                                .orElseThrow());
    }

    private static int indexOf(final List<String> lines, final String part) {
        return java.util.stream.IntStream.range(0, lines.size())
                .filter(at -> lines.get(at).contains(part))
                .findFirst()
                .orElseThrow(() -> new AssertionError(part + " in " + lines));
    }

    // Harm: a task comes back without its directory, or with one nobody accepted.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false, NOT_THERE", "true, REPLACED"})
    void aTaskWhoseDirectoryOfTheHostIsGoneOrReplacedStaysAsItWas(
            final boolean replaced, final String reason) throws Exception {
        final PoreloContext context = task("Exited (0)");
        final Path shared = exchanged(context);
        Files.move(shared, shared.resolveSibling("moved"));
        if (replaced) {
            Files.createDirectory(shared);
        }

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        refusedFor(resumed, shared, reason);
        assertThat(HelperStandIn.started(network())).as("no helper started").isZero();
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman start") || line.contains("podman rm"));
    }

    // Harm: the directory is exchanged between the look at it and the runtime's own mount.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"Exited (0)", "Up 4 minutes"})
    void aTaskThatHasAnotherDirectoryOfTheHostInsideIsStoppedAndKept(final String state)
            throws Exception {
        final PoreloContext context = task(state);
        final Path shared = exchanged(context);
        seenInside(Files.createDirectory(shared.resolveSibling("other")));

        comesUp();
        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        refusedFor(resumed, shared, "REPLACED");
        assertThat(runner.lines())
                .anyMatch(line -> line.contains("podman stop"))
                .noneMatch(line -> line.contains("podman rm"));
        assertThat(runner.lines().stream().filter(line -> line.contains("podman exec")).toList())
                .as("nothing of its agent ran")
                .allMatch(line -> line.contains("/porelo/exchange"));
    }

    // Harm: an attach begins the agent's session anew in a container that has another directory.
    @Test
    void anAgentsNewSessionInATaskWithAnotherDirectoryOfTheHostIsRefusedAndTheTaskStopped()
            throws Exception {
        final PoreloContext context = task("Up 4 minutes");
        final Path shared = exchanged(context);
        seenInside(Files.createDirectory(shared.resolveSibling("other")));

        final TaskResumer.SessionRefusal refused =
                new TaskResumer(context).sessionRefused(CONTAINER);

        assertThat(refused).isNotNull();
        assertThat(refused.lines()).anyMatch(line -> line.contains(shared.toString()));
        assertThat(refused.task()).isEqualTo(TaskResumer.SessionRefusal.After.STOPPED);
        assertThat(runner.lines()).anyMatch(line -> line.contains("podman stop"));
    }

    private static void refusedFor(
            final TaskControl.Resumed resumed, final Path shared, final String reason) {
        assertThat(resumed.outcome())
                .as("%s", resumed.problems())
                .isEqualTo(TaskControl.Outcome.HOST_DIRECTORY_REFUSED);
        final var refused = java.util.Objects.requireNonNull(resumed.directory());
        assertThat(refused.reason().name()).isEqualTo(reason);
        assertThat(resumed.problems()).singleElement().asString().contains(shared.toString());
        final java.io.StringWriter said = new java.io.StringWriter();
        final int code =
                ResumeLines.render(
                        resumed,
                        CONTAINER,
                        new java.io.PrintWriter(said),
                        new java.io.PrintWriter(said),
                        null);
        assertThat(TaskBringBack.resumeAnswer(CONTAINER, "uc", code, resumed.outcome()))
                .as("a refusal with its own exit code")
                .isInstanceOf(BringBackOutcome.Refused.class);
    }

    @Test
    void aTaskRecordedWithoutALookupPortIsRefusedBeforeAnyHelperStartsAndKeepsItsWork()
            throws Exception {
        // Harm: it comes back with no name resolving, or its work is taken for lost.
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final List<String> command = new java.util.ArrayList<>(services(context).command());
        final int at = command.indexOf("--lookup-port");
        command.subList(at, at + 2).clear();
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "egress", command, Map.of(), TaskHelpers.BEFORE)))
                .writeTo(state);
        final Map<Path, String> stateBefore = contents(state);

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.GUARANTEE_MISSING);
        assertThat(HelperStandIn.started(network())).as("no helper started").isZero();
        assertThat(contents(state)).as("its state as it was").isEqualTo(stateBefore);
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman start") || line.contains("podman rm"));
        final java.io.StringWriter said = new java.io.StringWriter();
        assertThat(
                        ResumeLines.render(
                                resumed,
                                CONTAINER,
                                new java.io.PrintWriter(said),
                                new java.io.PrintWriter(said),
                                null))
                .isEqualTo(69);
        assertThat(said.toString())
                .contains(
                        CONTAINER + " cannot be started again",
                        "earlier form of its network",
                        "its work is still in the stopped container",
                        "podman cp " + CONTAINER + ":/workspace ./recovered");
    }

    @Test
    void aRuntimeWithoutTheImageRoleSaysNothingOfAChangedImage() {
        final org.fuin.porelo.runtime.recording.BareRuntime bare =
                new org.fuin.porelo.runtime.recording.BareRuntime();
        final org.fuin.porelo.runtime.recording.RecordingRuntime.Task task =
                new org.fuin.porelo.runtime.recording.RecordingRuntime.Task(CONTAINER, ID);
        task.image = "porelo/uc";
        task.imageId = "made-from";
        bare.state().tasks.put(CONTAINER, task);
        final PoreloContext context =
                new PoreloContext(
                                runner,
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> bare);

        assertThat(context.containers().imageOf(CONTAINER))
                .as("the task names the image it was made from")
                .isPresent();
        assertThat(new TaskResumer(context).imageDrift(CONTAINER))
                .as("no newer build to compare with")
                .isNull();
    }

    @Test
    void aNameOfNoTaskIsRefused() throws Exception {
        final PoreloContext context = task("Exited (0)");

        assertThat(new TaskResumer(context).resume("shell").outcome())
                .isEqualTo(TaskControl.Outcome.NOT_A_TASK);
    }

    @Test
    void aTaskWhoseContainerIsGoneHasNothingToResume() throws Exception {
        final PoreloContext context = task("Exited (0)");
        runner.failing("{{.Id}}", 125, "Error: no such container " + ID);

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.NO_CONTAINER);
        assertThat(TaskBringBack.resumeRefusal(resumed.outcome()))
                .isEqualTo(StartRefusal.CONTAINER_GONE);
        final java.io.StringWriter error = new java.io.StringWriter();
        assertThat(
                        ResumeLines.render(
                                resumed,
                                CONTAINER,
                                new java.io.PrintWriter(new java.io.StringWriter()),
                                new java.io.PrintWriter(error),
                                null))
                .isEqualTo(69);
        assertThat(error.toString())
                .isEqualTo("porelo: there is no container " + CONTAINER + " to resume\n");
    }

    @Test
    void anUnreachableRuntimeRefusesAResumeBeforeHelpersOrStateChange() throws Exception {
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path record = context.paths().tasks().taskRecord(CONTAINER);
        final Path helpers = dir.resolve("helpers");
        final Path standIn = HelperStandIn.write(helpers, true);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "first",
                                        List.of(
                                                standIn.toString(),
                                                "--pid-file",
                                                state.resolve("first.pid").toString()),
                                        Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(state);
        final Map<Path, String> stateBefore = contents(state);
        final Map<Path, String> recordBefore = contents(record);
        final int asked = runner.lines().size();
        runner.failing("{{.Id}}", 125, "cannot connect to the runtime socket");
        try {
            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.RUNTIME_UNREACHABLE);
            assertThat(resumed.problems())
                    .singleElement()
                    .asString()
                    .contains("cannot connect to the runtime socket");
            assertThat(HelperStandIn.started(helpers)).isZero();
            assertThat(contents(state)).isEqualTo(stateBefore);
            assertThat(contents(record)).isEqualTo(recordBefore);
            assertThat(runner.lines().subList(asked, runner.lines().size()))
                    .allMatch(
                            line ->
                                    line.startsWith("podman ps ")
                                            || line.startsWith("podman container inspect "));
            final java.io.StringWriter output = new java.io.StringWriter();
            final java.io.StringWriter error = new java.io.StringWriter();
            assertThat(
                            ResumeLines.render(
                                    resumed,
                                    CONTAINER,
                                    new java.io.PrintWriter(output),
                                    new java.io.PrintWriter(error),
                                    null))
                    .isEqualTo(69);
            assertThat(output.toString()).isEmpty();
            assertThat(error.toString())
                    .startsWith("porelo: the runtime could not be asked about " + CONTAINER + ": ")
                    .contains("cannot connect to the runtime socket")
                    .doesNotContain("there is no container");
        } finally {
            HelperStandIn.stop(helpers);
        }
    }

    @Test
    void aRuntimeThatCannotListItsContainersRefusesAResumeBeforeHelpersOrStateChange()
            throws Exception {
        // Harm: the resume ended in an unexpected failure instead of saying that the runtime
        // could not be asked.
        final PoreloContext context = task("Exited (0)");
        // Replaces the listing the fixture answers, which the fake runner matches first.
        runner.failing("ps", 125, "cannot connect to the runtime socket");

        refusedUnasked(context);
    }

    @Test
    void aRuntimeThatStopsListingOnceItsContainerWasAskedForRefusesAResumeBeforeHelpersStart()
            throws Exception {
        // Harm: a listing that failed after the task was reserved and its container found ended
        // the resume in an unexpected failure instead of saying that the runtime could not be
        // asked.
        final java.util.concurrent.atomic.AtomicBoolean inspected =
                new java.util.concurrent.atomic.AtomicBoolean();
        final PoreloContext context =
                RulesLoadedAsPrepared.on(
                        enforcedTask(
                                "Exited (0)",
                                org.fuin.porelo.runtime.TestRuntimes.probing(
                                        org.fuin.porelo.runtime.TestRuntimes.HOLDING),
                                command -> {
                                    final String line = command.describe();
                                    if (line.contains("{{.Id}}")) {
                                        inspected.set(true);
                                    } else if (inspected.get() && line.startsWith("podman ps ")) {
                                        return new org.fuin.porelo.core.process.CommandResult(
                                                command,
                                                125,
                                                "",
                                                "cannot connect to the runtime socket");
                                    }
                                    return runner.run(command);
                                }));

        refusedUnasked(context);
        assertThat(inspected).as("its reservation listed it and its container was asked").isTrue();
    }

    /**
     * Resumes the task with one helper recorded and checks that the runtime's failure was answered
     * before anything started or changed.
     */
    private void refusedUnasked(final PoreloContext context) throws Exception {
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path record = context.paths().tasks().taskRecord(CONTAINER);
        final Path helpers = dir.resolve("helpers");
        final Path standIn = HelperStandIn.write(helpers, true);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "first",
                                        List.of(
                                                standIn.toString(),
                                                "--pid-file",
                                                state.resolve("first.pid").toString()),
                                        Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(state);
        final Map<Path, String> stateBefore = contents(state);
        final Map<Path, String> recordBefore = contents(record);
        try {
            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.RUNTIME_UNREACHABLE);
            assertThat(resumed.problems())
                    .singleElement()
                    .asString()
                    .contains("cannot connect to the runtime socket");
            assertThat(resumed.started()).isZero();
            assertThat(HelperStandIn.started(helpers)).isZero();
            assertThat(contents(state)).isEqualTo(stateBefore);
            assertThat(contents(record)).isEqualTo(recordBefore);
            assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman start"));
        } finally {
            HelperStandIn.stop(helpers);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(org.fuin.porelo.runtime.container.Guarantee.class)
    void aRuntimeWithoutAGuaranteeRefusesAResumeNamesItAndChangesNothing(
            final org.fuin.porelo.runtime.container.Guarantee lacking) throws Exception {
        final PoreloContext context =
                RulesLoadedAsPrepared.on(
                        enforcedTask(
                                "Exited (0)",
                                org.fuin.porelo.runtime.TestRuntimes.lacking(lacking)));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path record = context.paths().tasks().taskRecord(CONTAINER);
        final Path helpers = dir.resolve("helpers");
        final Path standIn = HelperStandIn.write(helpers, true);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "first",
                                        List.of(
                                                standIn.toString(),
                                                "--pid-file",
                                                state.resolve("first.pid").toString()),
                                        Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(state);
        // What a resume clears or closes: an ended run's marker and the last run's time limit.
        new org.fuin.porelo.app.taskstate.TaskDone(context.paths()).record(CONTAINER);
        final Map<Path, String> stateBefore = contents(state);
        final Map<Path, String> recordBefore = contents(record);
        final int asked = runner.lines().size();
        try {
            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.GUARANTEE_MISSING);
            assertThat(HelperStandIn.started(helpers)).as("no helper started").isZero();
            assertThat(contents(state)).as("its state as it was").isEqualTo(stateBefore);
            assertThat(contents(record)).as("its record as it was").isEqualTo(recordBefore);
            assertThat(runner.lines().subList(asked, runner.lines().size()))
                    .as("the runtime only asked, nothing started")
                    .allMatch(
                            line ->
                                    line.startsWith("podman ps ")
                                            || line.startsWith("podman container inspect "));
            final java.io.StringWriter output = new java.io.StringWriter();
            final java.io.StringWriter error = new java.io.StringWriter();
            assertThat(
                            ResumeLines.render(
                                    resumed,
                                    CONTAINER,
                                    new java.io.PrintWriter(output),
                                    new java.io.PrintWriter(error),
                                    null))
                    .isEqualTo(69);
            assertThat(output.toString()).isEmpty();
            assertThat(error.toString())
                    .isEqualTo(
                            "porelo: "
                                    + CONTAINER
                                    + " cannot be started again: "
                                    + RuntimeGuarantees.MISSING
                                    + RuntimeGuarantees.named(lacking)
                                    + "; the task is as it was\n");
        } finally {
            HelperStandIn.stop(helpers);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "RootlessNetworkCmd, slirp4netns, slirp4netns",
        "cat /etc/hosts, 10.1.0.194 host.containers.internal, 10.1.0.194"
    })
    void aMachineWithoutPastasMappingRefusesAResumeNamesThePackageAndChangesNothing(
            final String asked, final String answer, final String named) throws Exception {
        // Harm: a task comes back whose gate cannot be reached, or listens on the network.
        runner.answering(asked, answer);
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path helpers = dir.resolve("helpers");
        final Path standIn = HelperStandIn.write(helpers, true);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "first",
                                        List.of(
                                                standIn.toString(),
                                                "--pid-file",
                                                state.resolve("first.pid").toString()),
                                        Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(state);
        final Map<Path, String> stateBefore = contents(state);
        try {
            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.GUARANTEE_MISSING);
            assertThat(resumed.problems())
                    .singleElement()
                    .asString()
                    .contains(named, "package passt");
            assertThat(HelperStandIn.started(helpers)).as("no helper started").isZero();
            assertThat(contents(state)).as("its state as it was").isEqualTo(stateBefore);
            assertThat(runner.lines()).noneMatch(line -> line.contains("podman start"));
        } finally {
            HelperStandIn.stop(helpers);
        }
    }

    @Test
    void aRunningTaskOverARuntimeWithoutAGuaranteeIsStillAnsweredRunning() throws Exception {
        // Harm: a task that runs is refused only because a stopped one could not come back.
        final PoreloContext context =
                RulesLoadedAsPrepared.on(
                        enforcedTask(
                                "Up 4 minutes",
                                org.fuin.porelo.runtime.TestRuntimes.lacking(
                                        org.fuin.porelo.runtime.container.Guarantee
                                                .PROCESS_LIMIT)));

        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.ALREADY_RUNNING);
    }

    private static Map<Path, String> contents(final Path directory) throws java.io.IOException {
        final Map<Path, String> contents = new java.util.HashMap<>();
        try (var files = Files.walk(directory)) {
            for (final Path file : files.toList()) {
                contents.put(
                        directory.relativize(file),
                        Files.isDirectory(file)
                                ? "directory"
                                : java.util.Base64.getEncoder()
                                        .encodeToString(Files.readAllBytes(file)));
            }
        }
        return contents;
    }

    @Test
    void aStoppedTaskIsNotStartedWhereTheInstallationKindCannotBeRead(
            @org.junit.jupiter.api.io.TempDir final Path features) throws Exception {
        final PoreloContext context = task("Exited (0)");
        org.fuin.porelo.app.messaging.HostKinds.record(context.paths().hostDirectory(), "server");
        final org.fuin.porelo.app.messaging.HostPerson host =
                org.fuin.porelo.app.messaging.HostKinds.reading(context, dir.resolve("helper"));
        final int asked = runner.lines().size();

        final TaskControl.Resumed resumed =
                new TaskResumer(
                                context,
                                org.fuin.porelo.core.feature.FeatureLocks.at(features),
                                host::present)
                        .resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.FEATURES_UNCHECKED);
        assertThat(resumed.problems())
                .singleElement()
                .asString()
                .startsWith("whether this machine is a host cannot be said")
                .contains("installation server is neither local nor host");
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .as("no container start")
                .noneMatch(line -> line.contains("podman start"));
    }

    // Harm: 'task resume' and 'task attach' start a task over the person's bound, and the kernel
    // ends another one's agent for it.
    @Test
    void aStoppedTaskThatDoesNotFitThePersonsMemoryIsNotStarted() throws Exception {
        final PoreloContext context = task("Exited (0)");
        MemorySlice.free(context, 100);
        final int asked = runner.lines().size();
        final java.io.StringWriter err = new java.io.StringWriter();

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);
        final int code =
                TaskResumeCommand.resume(
                        context,
                        CONTAINER,
                        new java.io.PrintWriter(new java.io.StringWriter()),
                        new java.io.PrintWriter(err, true),
                        null);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.MEMORY_SHORT);
        assertThat(code).as("may be asked again").isEqualTo(75);
        assertThat(err.toString()).contains("100 MiB are free", "stop a task", "it is as it was");
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .as("no container start")
                .noneMatch(line -> line.contains("podman start"));
    }

    // Harm: a person stops a task to make room for one that can never come back.
    @Test
    void aTaskThatCanNeverComeBackSaysSoThoughMemoryIsShort() throws Exception {
        final PoreloContext context = task("Exited (0)");
        MemorySlice.free(context, 100);
        final Path state = context.paths().tasks().containerState(CONTAINER);

        helper("watcher", List.of("unused", "--pid", "11")).writeTo(state);
        final TaskControl.Resumed incomplete = new TaskResumer(context).resume(CONTAINER);
        assertThat(incomplete.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
        assertThat(incomplete.problems()).anyMatch(problem -> problem.contains("fresh start"));

        TaskRecordArchive.deleteTree(state);
        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .as("a restart took its state and nothing was saved")
                .isEqualTo(TaskControl.Outcome.PREDATES_RESTART);

        final Path saved = context.paths().tasks().taskRecord(CONTAINER);
        helper("watcher", List.of("unused", "--pid", "11")).writeTo(saved);
        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .as("saved without a start instant")
                .isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);

        helper("gate", List.of("porelo", "gate", "serve")).writeTo(saved);
        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .as("its tokens were never kept: there is no vault")
                .isEqualTo(TaskControl.Outcome.TOKENS_NOT_KEPT);
        assertThat(state).as("nothing was put back").doesNotExist();
    }

    private static TaskHelpers helper(final String name, final List<String> command) {
        return new TaskHelpers(
                List.of(new TaskHelpers.Helper(name, command, Map.of(), TaskHelpers.AFTER)));
    }

    // Harm: a stopped task comes back and reads on with a sign-in the person took back, or with
    // all that sign-in may do.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void aStoppedTaskWhoseLentCredentialIsGoneOrNotRecordedWholeIsNotStarted(final boolean whole)
            throws Exception {
        final PoreloContext context = brokered(task("Exited (0)"));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        bothTokens(state);
        final List<TaskHelpers.Helper> helpers =
                new java.util.ArrayList<>(TaskHelpers.readFrom(state).helpers());
        final TaskHelpers.Helper broker = helpers.removeLast();
        final List<String> command = new java.util.ArrayList<>(broker.command());
        command.addAll(
                List.of(
                        "--loan",
                        "a-service=robin-forge"
                                + (whole
                                        ? "|"
                                                + "0".repeat(64)
                                                + "|forge-a|https://forge.example/|"
                                                + org.fuin.porelo.app.account.RecordLoan.SERVICE
                                                + "|read|https://api.forge.example"
                                        : "")));
        helpers.add(
                new TaskHelpers.Helper(
                        broker.name(), command, broker.environment(), broker.phase()));
        new TaskHelpers(helpers).writeTo(state);
        final java.io.StringWriter err = new java.io.StringWriter();

        final int code =
                TaskResumeCommand.resume(
                        context,
                        CONTAINER,
                        new java.io.PrintWriter(new java.io.StringWriter()),
                        new java.io.PrintWriter(err, true),
                        null);

        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.LOAN_REFUSED);
        assertThat(code).isEqualTo(69);
        assertThat(TaskBringBack.resumeRefusal(TaskControl.Outcome.LOAN_REFUSED))
                .isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
        assertThat(err.toString())
                .contains(
                        "credential 'a-service'",
                        whole ? "porelo credentials sign-in --instance" : "start a new task",
                        "the task is as it was");
        nothingStarted();
    }

    @Test
    void aTaskThatIsUpIsNotWeighed() throws Exception {
        final PoreloContext context = task("Up 4 minutes");
        MemorySlice.free(context, 100);

        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.ALREADY_RUNNING);
    }

    @Test
    void aStoppedTaskIsNotStartedWhileTheFilterOrTheHostsForgeIsBeingTakenOut(
            @org.junit.jupiter.api.io.TempDir final Path features) throws Exception {
        final PoreloContext context = task("Exited (0)");
        for (final String feature : List.of("filter", "forge")) {
            Files.createFile(features.resolve(feature + ".lock"));
            Files.createDirectory(features.resolve(feature + ".d"));
        }
        final org.fuin.porelo.core.feature.FeatureLocks locks =
                org.fuin.porelo.core.feature.FeatureLocks.at(features);
        final int asked = runner.lines().size();

        for (final String feature : List.of("filter", "forge")) {
            final var removal =
                    (org.fuin.porelo.core.feature.FeatureLocks.Taken) locks.take(feature);
            try (AutoCloseable taken = removal.lock()) {
                final TaskControl.Resumed resumed =
                        new TaskResumer(context, locks, () -> true).resume(CONTAINER);
                assertThat(resumed.outcome())
                        .isEqualTo(
                                "filter".equals(feature)
                                        ? TaskControl.Outcome.FILTER_BEING_TAKEN_OUT
                                        : TaskControl.Outcome.FORGE_BEING_TAKEN_OUT);
                assertThat(resumed.problems())
                        .singleElement()
                        .asString()
                        .contains("is being taken out");
                assertThat(
                                java.util.Objects.requireNonNull(
                                                TaskBringBack.resumeRefusal(resumed.outcome()))
                                        .exitCode())
                        .isEqualTo(75);
            }
        }
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .as("no container start")
                .noneMatch(line -> line.contains("podman start"));
    }

    // Harm: a task brought back says of itself what its first start found, or nothing.
    @Test
    void aTaskBroughtBackRecordsWhatItLacksNow() throws Exception {
        final PoreloContext context = task("Exited (0)");
        runner.answering(
                "ps", CONTAINER + "\tExited (0)\t\t\tuc\toffline\t\t\t" + ID + "\t\tstandard\n");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        Files.writeString(state.resolve("lacks"), "an earlier start's word\n");

        comesUp();
        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome())
                .as("%s", resumed.problems())
                .isEqualTo(TaskControl.Outcome.RESUMED);
        assertThat(org.fuin.porelo.app.taskstate.TaskLacks.read(state))
                .hasValueSatisfying(
                        lacks -> assertThat(lacks).doesNotContain("an earlier start's word"));
    }

    // Harm: a task comes back without its screen, or an older one is given a screen its image
    // lacks.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"screen, 1", "'', 0"})
    void aTaskBroughtBackGetsItsScreenAgainByItsOwnRecord(final String view, final int starts)
            throws Exception {
        final PoreloContext context = task("Exited (0)");
        runner.answering(
                "ps", CONTAINER + "\tExited (0)\t\t\tuc\toffline\t\t\t" + ID + "\t\tstandard\n");
        Files.writeString(
                context.paths()
                        .tasks()
                        .containerState(CONTAINER)
                        .resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\":12,\"mode\":\"agent\",\"view\":\"" + view + "\"}");

        comesUp();
        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome())
                .as("%s", resumed.problems())
                .isEqualTo(TaskControl.Outcome.RESUMED);
        assertThat(
                        runner.invocations().stream()
                                .filter(each -> each.arguments().contains("porelo-view")))
                .hasSize(starts);
    }

    // Harm: a task its project put behind gVisor's kernel comes back on the machine's own.
    @Test
    void aStoppedGvisorTaskDoesNotComeBackWhereGvisorIsMissing() throws Exception {
        final PoreloContext context = task("Exited (0)");
        runner.answering(
                "ps", CONTAINER + "\tExited (0)\t\t\tuc\toffline\t\t\t" + ID + "\t\tgvisor\n");

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.GUARANTEE_MISSING);
        assertThat(resumed.problems())
                .singleElement()
                .asString()
                .contains("gVisor is not installed", "porelo-gvisor.sh install");
        assertThat(runner.lines()).noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aRuntimeWithoutTheProcessRoleRefusesAResumeNamesItAndChangesNothing() throws Exception {
        final PoreloContext context =
                RulesLoadedAsPrepared.on(
                        enforcedTask(
                                "Exited (0)",
                                org.fuin.porelo.runtime.TestRuntimes.withoutProcesses()));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path record = context.paths().tasks().taskRecord(CONTAINER);
        final Path helpers = dir.resolve("helpers");
        final Path standIn = HelperStandIn.write(helpers, true);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "first",
                                        List.of(
                                                standIn.toString(),
                                                "--pid-file",
                                                state.resolve("first.pid").toString()),
                                        Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(state);
        // What a resume clears: an ended run's marker.
        new org.fuin.porelo.app.taskstate.TaskDone(context.paths()).record(CONTAINER);
        final Map<Path, String> stateBefore = contents(state);
        final Map<Path, String> recordBefore = contents(record);
        final int asked = runner.lines().size();
        try {
            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.GUARANTEE_MISSING);
            assertThat(HelperStandIn.started(helpers)).as("no helper started").isZero();
            assertThat(contents(state)).as("its state as it was").isEqualTo(stateBefore);
            assertThat(contents(record)).as("its record as it was").isEqualTo(recordBefore);
            assertThat(org.fuin.porelo.app.taskstate.TaskLifecycle.resumeLock(state, CONTAINER))
                    .as("no resume lock")
                    .doesNotExist();
            assertThat(context.paths().tasks().reservationsLock())
                    .as("no reservation taken")
                    .doesNotExist();
            assertThat(context.paths().tasks().identity(CONTAINER))
                    .as("no reservation recorded")
                    .doesNotExist();
            assertThat(runner.lines().subList(asked, runner.lines().size()))
                    .as("the runtime only asked, nothing started")
                    .allMatch(
                            line ->
                                    line.startsWith("podman ps ")
                                            || line.startsWith("podman container inspect "));
            assertThat(TaskBringBack.resumeRefusal(resumed.outcome()))
                    .isEqualTo(StartRefusal.MACHINE_UNSUPPORTED);
            final java.io.StringWriter output = new java.io.StringWriter();
            final java.io.StringWriter error = new java.io.StringWriter();
            assertThat(
                            ResumeLines.render(
                                    resumed,
                                    CONTAINER,
                                    new java.io.PrintWriter(output),
                                    new java.io.PrintWriter(error),
                                    null))
                    .isEqualTo(69);
            assertThat(output.toString()).isEmpty();
            assertThat(error.toString())
                    .isEqualTo(
                            "porelo: "
                                    + CONTAINER
                                    + " cannot be started again: starting a task again needs the"
                                    + " container runtime's process role, which this machine's"
                                    + " runtime does not have: its tasks do not run as processes"
                                    + " of this machine; the task is as it was\n");
        } finally {
            HelperStandIn.stop(helpers);
        }
    }

    @Test
    void aRunningTaskOverARuntimeWithoutTheProcessRoleIsRefusedAndKeepsRunning() throws Exception {
        // Harm: its rules check enters the task, cannot, writes hooks.log and stops the running
        // container with its helpers, where the missing role is only to be named.
        final PoreloContext context =
                enforcedTask(
                        "Up 4 minutes", org.fuin.porelo.runtime.TestRuntimes.withoutProcesses());
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Map<Path, String> stateBefore = contents(state);
        final int asked = runner.lines().size();

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.GUARANTEE_MISSING);
        assertThat(resumed.problems()).singleElement().asString().contains("process role");
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .as("neither stopped nor removed")
                .noneMatch(
                        line ->
                                line.contains("podman stop")
                                        || line.contains("podman kill")
                                        || line.contains("podman rm"));
        assertThat(state.resolve("hooks.log")).as("no hooks.log line").doesNotExist();
        assertThat(contents(state)).as("its state as it was").isEqualTo(stateBefore);
    }

    @Test
    void aRuntimeThatCannotStartAStoppedContainerAgainRefusesAResumeAndChangesNothing()
            throws Exception {
        final PoreloContext context =
                RulesLoadedAsPrepared.on(
                        enforcedTask(
                                "Exited (0)",
                                org.fuin.porelo.runtime.TestRuntimes.withoutRestarts(
                                        org.fuin.porelo.runtime.TestRuntimes.HOLDING)));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path record = context.paths().tasks().taskRecord(CONTAINER);
        final Path helpers = dir.resolve("helpers");
        final Path standIn = HelperStandIn.write(helpers, true);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "first",
                                        List.of(
                                                standIn.toString(),
                                                "--pid-file",
                                                state.resolve("first.pid").toString()),
                                        Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(state);
        // What a resume clears: an ended run's marker.
        new org.fuin.porelo.app.taskstate.TaskDone(context.paths()).record(CONTAINER);
        final Map<Path, String> stateBefore = contents(state);
        final Map<Path, String> recordBefore = contents(record);
        final int asked = runner.lines().size();
        try {
            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.RESTART_UNSUPPORTED);
            assertThat(HelperStandIn.started(helpers)).as("no helper started").isZero();
            assertThat(contents(state)).as("its state as it was").isEqualTo(stateBefore);
            assertThat(contents(record)).as("its record as it was").isEqualTo(recordBefore);
            assertThat(runner.lines().subList(asked, runner.lines().size()))
                    .as("the runtime only asked, nothing started")
                    .allMatch(
                            line ->
                                    line.startsWith("podman ps ")
                                            || line.startsWith("podman container inspect "));
            assertThat(TaskBringBack.resumeRefusal(resumed.outcome()))
                    .isEqualTo(StartRefusal.MACHINE_UNSUPPORTED);
            final java.io.StringWriter output = new java.io.StringWriter();
            final java.io.StringWriter error = new java.io.StringWriter();
            assertThat(
                            ResumeLines.render(
                                    resumed,
                                    CONTAINER,
                                    new java.io.PrintWriter(output),
                                    new java.io.PrintWriter(error),
                                    null))
                    .isEqualTo(69);
            assertThat(output.toString()).isEmpty();
            assertThat(error.toString())
                    .isEqualTo(
                            "porelo: "
                                    + CONTAINER
                                    + " cannot be started again: this machine's container runtime"
                                    + " cannot start a stopped container again; the task is as it"
                                    + " was\n");
        } finally {
            HelperStandIn.stop(helpers);
        }
    }

    @Test
    void aRunningTaskOverARuntimeThatCannotStartOneAgainIsStillAnsweredRunning() throws Exception {
        // Harm: a task that runs is refused only because a stopped one could not be started again.
        final PoreloContext context =
                RulesLoadedAsPrepared.on(
                        enforcedTask(
                                "Up 4 minutes",
                                org.fuin.porelo.runtime.TestRuntimes.withoutRestarts(
                                        org.fuin.porelo.runtime.TestRuntimes.HOLDING)));

        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.ALREADY_RUNNING);
    }

    @Test
    void aRunningTaskIsNotStartedTwice() throws Exception {
        final PoreloContext context = task("Up 4 minutes");
        final int asked = runner.lines().size();

        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.ALREADY_RUNNING);
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .as("no container start")
                .noneMatch(line -> line.contains("podman start"));
    }

    /** Whether the caller is a narrowing that holds the task's locks. */
    private static boolean underTheGrantLock() {
        return StackWalker.getInstance()
                .walk(frames -> frames.anyMatch(each -> "narrowHeld".equals(each.getMethodName())));
    }

    private static void held(final java.util.concurrent.CountDownLatch release) {
        try {
            if (!release.await(30, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new IllegalStateException("the withdrawal was never released");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void aResumeWaitsForAWithdrawal() throws Exception {
        // Harm: a run started under a withdrawal gets the name back, or is taken as withdrawn.
        final java.util.concurrent.CountDownLatch inside =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release =
                new java.util.concurrent.CountDownLatch(1);
        final PoreloContext base =
                RulesLoadedAsPrepared.on(
                        enforcedTask(
                                "Up 4 minutes",
                                org.fuin.porelo.runtime.TestRuntimes.PODMAN,
                                command -> {
                                    final var answer = runner.run(command);
                                    if (command.describe().startsWith("podman ps ")
                                            && underTheGrantLock()) {
                                        // Stopped only now, past the narrow's look at whether it
                                        // runs: a resume that came now would find it stopped and
                                        // start it again.
                                        runner.answering(
                                                "ps",
                                                CONTAINER
                                                        + "\tExited (0)\t\t\tuc\tguarded\t\t\t"
                                                        + ID
                                                        + "\n");
                                        inside.countDown();
                                        held(release);
                                    }
                                    return answer;
                                }));
        final Path state = base.paths().tasks().containerState(CONTAINER);
        org.fuin.porelo.wire.GrantedNames.add(state, "example.test");
        final PoreloContext narrowing =
                new TaskProcessFixture(new TaskPid(4242, 4711L), () -> true).on(base);
        comesUp();
        final java.util.concurrent.CountDownLatch startedAgain =
                new java.util.concurrent.CountDownLatch(1);
        runner.beforeStart(command -> startedAgain.countDown());
        try (var threads = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            try {
                final java.util.concurrent.Future<RunningEgress.Withdrawal> withdrawal =
                        threads.submit(
                                () ->
                                        new RunningEgress(narrowing)
                                                .narrow(
                                                        CONTAINER,
                                                        List.of("example.test"),
                                                        RunningEgress.Scope.RUN,
                                                        false));
                assertThat(inside.await(15, java.util.concurrent.TimeUnit.SECONDS))
                        .as("the narrow holds its locks and read the task as running")
                        .isTrue();
                final java.util.concurrent.FutureTask<TaskControl.Resumed> resumed =
                        new java.util.concurrent.FutureTask<>(
                                () -> new TaskResumer(base).resume(CONTAINER));
                final Thread resuming = new Thread(resumed, "resume");
                resuming.setDaemon(true);
                resuming.start();
                org.fuin.porelo.app.base.Races.waitsAtTheLock(
                        new java.util.concurrent.atomic.AtomicReference<>(resuming));

                assertThat(startedAgain.getCount())
                        .as("no start again while the withdrawal runs")
                        .isEqualTo(1);
                assertThat(resumed.isDone()).as("the resume waits at its lock").isFalse();

                release.countDown();
                assertThat(withdrawal.get(15, java.util.concurrent.TimeUnit.SECONDS).outcome())
                        .isEqualTo(RunningEgress.Outcome.NARROWED);
                final TaskControl.Resumed answered =
                        resumed.get(60, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(answered.outcome())
                        .as("resumed: %s", answered.problems())
                        .isEqualTo(TaskControl.Outcome.RESUMED);
                assertThat(startedAgain.getCount())
                        .as("started again once the withdrawal returned")
                        .isZero();
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void aRunningTaskIsProbedBeforeItIsHandedBackAndStoppedWhereItsBlockDoesNotHold()
            throws Exception {
        final List<String> probed = new java.util.ArrayList<>();
        final PoreloContext context =
                task(
                        "Up 4 minutes",
                        (container, target, listening) -> {
                            probed.add(container);
                            return new org.fuin.porelo.runtime.container.ProbeResult.Open(
                                    "169.254.1.2:41234");
                        });
        final int asked = runner.lines().size();

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(probed).containsExactly(CONTAINER);
        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.BLOCK_OPEN);
        assertThat(resumed.problems()).anyMatch(line -> line.contains("169.254.1.2:41234"));
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .as("stopped, never removed")
                .anyMatch(line -> line.contains("podman stop"))
                .noneMatch(line -> line.contains("podman rm"));
    }

    /** Harm: a task nobody could show closed would run on, told of as taken down. */
    @Test
    void aTaskWhoseBlockIsNotShownAndThatCannotBeStoppedIsSaidToRunOn() throws Exception {
        final PoreloContext context =
                task(
                        "Exited (0)",
                        (container, target, listening) -> {
                            runner.failing("podman stop", 125, "runtime refused");
                            return new org.fuin.porelo.runtime.container.ProbeResult.Unreadable(
                                    "the firewall counted no refused query");
                        });
        comesUp();

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.NOT_TAKEN_BACK);
        assertThat(resumed.problems())
                .anyMatch(line -> line.contains("counted no refused query"))
                .anyMatch(line -> line.contains("could not be stopped"));
    }

    @Test
    void aResumedTaskIsProbedAsAStartIsAndHandedBackWhenItsBlockHolds() throws Exception {
        final List<String> probed = new java.util.ArrayList<>();
        final PoreloContext context =
                task(
                        "Exited (0)",
                        (container, target, listening) -> {
                            probed.add(container);
                            return new org.fuin.porelo.runtime.container.ProbeResult.Holds();
                        });

        comesUp();
        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(probed).as("outcome %s", resumed.outcome()).containsExactly(CONTAINER);
        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.RESUMED);
    }

    @Test
    void aResumedTasksBrokersAreToldTheTraceOfTheResumeAndNoRecordedOne() throws Exception {
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path helpers = dir.resolve("helpers");
        final List<TaskHelpers.Helper> brokers = new java.util.ArrayList<>();
        for (final String name : List.of("vault", "repository")) {
            final Path program = dir.resolve("broker-" + name);
            Files.writeString(
                    program,
                    "#!/bin/sh\nenv > '"
                            + dir.resolve(name + ".env")
                            + "'\n"
                            + HelperStandIn.lines(HelperStandIn.registry(helpers), true));
            assertThat(program.toFile().setExecutable(true)).isTrue();
            brokers.add(
                    new TaskHelpers.Helper(
                            name,
                            List.of(
                                    program.toString(),
                                    "--pid-file",
                                    state.resolve(name + ".pid").toString(),
                                    "--credential",
                                    "an-account",
                                    "--port",
                                    String.valueOf(freePort())),
                            Map.of(
                                    "TRACEPARENT",
                                    "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01",
                                    "OTEL_EXPORTER_OTLP_HEADERS",
                                    "marker-value"),
                            TaskHelpers.BEFORE));
        }
        new TaskHelpers(brokers).writeTo(state);
        Files.writeString(state.resolve(TaskSecrets.PROVIDER_FILE), "a-token");
        Files.writeString(state.resolve(TaskSecrets.REPOSITORY_FILE), "a-token");

        try (RecordedHere here = new RecordedHere();
                Span resume = here.span()) {
            new TaskResumer(context).resume(CONTAINER);

            for (final String name : List.of("vault", "repository")) {
                assertThat(Files.readAllLines(dir.resolve(name + ".env")))
                        .as(name)
                        .contains("TRACEPARENT=" + resume.trace())
                        .anyMatch(line -> line.startsWith("OTEL_SERVICE_NAME=porelo-"))
                        .as("a collector's header may hold a key")
                        .noneMatch(line -> line.contains("marker-value"));
            }
        } finally {
            HelperStandIn.stop(helpers);
        }
    }

    @Test
    void aResumeThatThrowsEndsTheHelpersItHadStarted() throws Exception {
        // Each helper is in a session of its own, so no signal of a terminal ends it.
        final PoreloContext context = task("Exited (0)");
        final String seconds = "317";
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "first",
                                        List.of("sleep", seconds),
                                        java.util.Map.of(),
                                        TaskHelpers.BEFORE),
                                new TaskHelpers.Helper(
                                        "second",
                                        List.of("sleep", seconds),
                                        java.util.Map.of("NO=NAME", "refused by the JDK"),
                                        TaskHelpers.BEFORE)))
                .writeTo(context.paths().tasks().containerState(CONTAINER));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new TaskResumer(context).resume(CONTAINER))
                .isInstanceOf(IllegalArgumentException.class);

        final List<ProcessHandle> left =
                ProcessHandle.current()
                        .children()
                        .filter(
                                child ->
                                        List.of(child.info().arguments().orElse(new String[0]))
                                                .contains(seconds))
                        .toList();
        try {
            assertThat(left)
                    .as("the task was not handed back, so the first helper is gone")
                    .isEmpty();
        } finally {
            left.forEach(ProcessHandle::destroyForcibly);
        }
    }

    @Test
    void aResumeWhoseContainerCannotBeStoppedAgainLeavesItsHelpersWithIt() throws Exception {
        // Harm: helpers ended, and the pid files that name them forgotten, while the container
        // the resume started may still run: it runs without them, and no stop finds them after.
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "watch",
                                        List.of("sleep", "1"),
                                        java.util.Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);
        // A helper of the task its pid file names, as one still up from before.
        final Process helper = new ProcessBuilder("sleep", "600").start();
        try {
            org.fuin.porelo.wire.HelperPid.record(state.resolve("relay.pid"), helper.toHandle());
            // Started, but no process is named for it, and the stop that takes it down is refused.
            runner.failing("podman stop", 125, "runtime refused");

            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.problems())
                    .anyMatch(problem -> problem.contains("could not be stopped"));
            assertThat(helper.isAlive())
                    .as("the helper stays with a container that may still run")
                    .isTrue();
            assertThat(state.resolve("relay.pid")).exists();
        } finally {
            helper.destroyForcibly();
        }
    }

    @Test
    void aResumedTaskWhoseProbeShowsNothingIsStoppedAndRefusedAsUnreadable() throws Exception {
        final PoreloContext context =
                task(
                        "Exited (0)",
                        (container, target, listening) ->
                                new org.fuin.porelo.runtime.container.ProbeResult.Unreadable(
                                        "the probe did not end within 30 seconds"));
        comesUp();
        final int asked = runner.lines().size();

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.BLOCK_UNREADABLE);
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .anyMatch(line -> line.contains("podman stop"))
                .noneMatch(line -> line.contains("podman rm"));
    }

    @Test
    void anAgentsSessionMadeAnewInARunningTaskIsProbedFirst() throws Exception {
        final List<String> probed = new java.util.ArrayList<>();
        final PoreloContext context =
                task(
                        "Up 4 minutes",
                        (container, target, listening) -> {
                            probed.add(container);
                            return new org.fuin.porelo.runtime.container.ProbeResult.Open(
                                    "169.254.1.2:41234");
                        });

        final TaskResumer.SessionRefusal refused =
                new TaskResumer(context).sessionRefused(CONTAINER);

        assertThat(probed).containsExactly(CONTAINER);
        assertThat(refused).isNotNull();
        assertThat(refused.lines()).anyMatch(line -> line.contains("does not hold"));
        assertThat(refused.task()).isEqualTo(TaskResumer.SessionRefusal.After.STOPPED);
        assertThat(runner.lines()).anyMatch(line -> line.contains("podman stop"));
    }

    @Test
    void aTaskThatCouldNotBeStoppedIsNotSaidToBe() throws Exception {
        final PoreloContext context =
                task(
                        "Up 4 minutes",
                        (container, target, listening) ->
                                new org.fuin.porelo.runtime.container.ProbeResult.Open(
                                        "169.254.1.2:41234"));
        runner.failing("podman stop", 125, "Error: the stop was refused");

        final TaskResumer.SessionRefusal refused =
                new TaskResumer(context).sessionRefused(CONTAINER);

        assertThat(refused).isNotNull();
        assertThat(refused.lines()).anyMatch(line -> line.contains("could not be stopped"));
        assertThat(refused.task().of(CONTAINER))
                .contains("may still run")
                .doesNotContain("was stopped");
    }

    @Test
    void aSessionInARunningTaskWhoseProbeShowedNothingIsRefusedAndTheTaskKeepsRunning()
            throws Exception {
        // A session already at work there is not killed by a probe that could not read.
        final PoreloContext context = task("Up 4 minutes", UNREADABLE);
        final int asked = runner.lines().size();

        final TaskResumer.SessionRefusal refused =
                new TaskResumer(context).sessionRefused(CONTAINER);

        assertThat(refused).as("no new session").isNotNull();
        assertThat(refused.task()).isEqualTo(TaskResumer.SessionRefusal.After.KEPT);
        assertThat(refused.lines()).anyMatch(line -> line.contains("did not end within"));
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .as("neither its container nor a helper is stopped")
                .noneMatch(line -> line.contains("podman stop") || line.contains("podman kill"));
    }

    @Test
    void aRunningTaskWhoseProbeShowedNothingIsNotHandedBackAndKeepsRunning() throws Exception {
        final PoreloContext context = task("Up 4 minutes", UNREADABLE);
        final int asked = runner.lines().size();

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.BLOCK_UNREADABLE_KEPT);
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .noneMatch(line -> line.contains("podman stop") || line.contains("podman kill"));
    }

    /** A probe that could not read anything. */
    private static final org.fuin.porelo.runtime.container.TaskNetwork UNREADABLE =
            (container, target, listening) ->
                    new org.fuin.porelo.runtime.container.ProbeResult.Unreadable(
                            "the probe did not end within 30 seconds");

    /** A probe that records each task it probes, and shows the block holding. */
    private static org.fuin.porelo.runtime.container.TaskNetwork recording(
            final List<String> probed) {
        return (container, target, listening) -> {
            probed.add(container);
            return new org.fuin.porelo.runtime.container.ProbeResult.Holds();
        };
    }

    /** The test's own process, which runs: a container's process as the runtime names it. */
    private static TaskPid ownProcess() {
        final ProcessHandle own = ProcessHandle.current();
        return new TaskPid(
                own.pid(), org.fuin.porelo.wire.ProcessStart.ticks(own.pid()).orElseThrow());
    }

    @Test
    void aResumeWithoutTheRulesItsStartRecordedIsRefusedAndTheTaskStoppedNotRemoved()
            throws Exception {
        // The nftables enforcement every context has: the record is read before anything enters
        // the task, so no nsenter or nft is needed to refuse.
        final List<String> probed = new java.util.ArrayList<>();
        final PoreloContext context =
                new TaskProcessFixture(ownProcess(), () -> true)
                        .on(enforcedTask("Exited (0)", recording(probed)));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        assertThat(state.resolve("ruleset.nft")).doesNotExist();
        final int asked = runner.lines().size();

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.EGRESS_RULES_DIFFER);
        assertThat(resumed.problems())
                .anyMatch(line -> line.contains("could not be verified"))
                .anyMatch(line -> line.contains("cannot be read"))
                .anyMatch(line -> line.contains("porelo doctor"));
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .as("stopped, never removed")
                .anyMatch(line -> line.contains("podman start"))
                .anyMatch(line -> line.contains("podman stop"))
                .noneMatch(line -> line.contains("podman rm"));
        assertThat(probed).as("refused before the probe or anything else").isEmpty();
        assertThat(Files.readString(state.resolve("hooks.log")))
                .contains("egress verify")
                .contains("cannot be read");
    }

    @Test
    void aResumeWhoseLoadedRulesDifferFromTheRecordedOnesIsRefusedWithEachDifference()
            throws Exception {
        final RecordingEnforcement enforcement = new RecordingEnforcement(dir);
        enforcement.differences = List.of("not decided: ip daddr 0.0.0.0/0 accept");
        final PoreloContext context =
                enforcedTask("Exited (0)", org.fuin.porelo.runtime.TestRuntimes.HOLDING)
                        .withEnforcement(any -> enforcement);
        final int asked = runner.lines().size();

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.EGRESS_RULES_DIFFER);
        assertThat(enforcement.calls)
                .as("compared with the record, right after the container's start")
                .containsSubsequence(
                        "enforced " + CONTAINER, "verify " + CONTAINER + " ruleset.nft")
                .noneMatch(call -> call.startsWith("probe"));
        assertThat(resumed.problems())
                .contains(
                        "the egress rules loaded in "
                                + CONTAINER
                                + " differ: not decided: ip daddr 0.0.0.0/0 accept");
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .anyMatch(line -> line.contains("podman stop"))
                .noneMatch(line -> line.contains("podman rm"));
    }

    @Test
    void aResumeWhoseLoadedRulesAreTheRecordedOnesGoesOnToTheProbe() throws Exception {
        final RecordingEnforcement enforcement = new RecordingEnforcement(dir);
        final PoreloContext context =
                enforcedTask("Exited (0)", org.fuin.porelo.runtime.TestRuntimes.HOLDING)
                        .withEnforcement(any -> enforcement);

        comesUp();
        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome())
                .as("%s", resumed.problems())
                .isEqualTo(TaskControl.Outcome.RESUMED);
        assertThat(enforcement.calls)
                .containsSubsequence("verify " + CONTAINER + " ruleset.nft", "probe " + CONTAINER);
    }

    @Test
    void aRunningTaskWhoseLoadedRulesDifferIsStoppedBeforeASessionIsHandedOut() throws Exception {
        final RecordingEnforcement enforcement = new RecordingEnforcement(dir);
        enforcement.differences = List.of("missing: ip daddr 169.254.1.2 tcp dport 443 accept");
        final PoreloContext context =
                enforcedTask("Up 4 minutes", org.fuin.porelo.runtime.TestRuntimes.HOLDING)
                        .withEnforcement(any -> enforcement);
        final int asked = runner.lines().size();

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.EGRESS_RULES_DIFFER);
        assertThat(enforcement.calls).noneMatch(call -> call.startsWith("probe"));
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .anyMatch(line -> line.contains("podman stop"))
                .noneMatch(line -> line.contains("podman rm") || line.contains("podman start"));
    }

    @Test
    void aRuntimeThatCannotNameARunningTasksProcessRefusesItAndStopsItNotAnInternalError()
            throws Exception {
        // The runtime's own failure while the handle is rebuilt: escaped as an internal error, it
        // left the task already running up with no check of its rules.
        final RecordingEnforcement enforcement = new RecordingEnforcement(dir);
        enforcement.failing =
                new org.fuin.porelo.runtime.ContainerException(
                        "podman did not answer for " + CONTAINER);
        final PoreloContext context =
                enforcedTask("Up 4 minutes", org.fuin.porelo.runtime.TestRuntimes.HOLDING)
                        .withEnforcement(any -> enforcement);
        final int asked = runner.lines().size();

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.EGRESS_RULES_DIFFER);
        assertThat(resumed.problems())
                .contains(
                        "the egress rules loaded in "
                                + CONTAINER
                                + " could not be verified: podman did not answer for "
                                + CONTAINER);
        assertThat(enforcement.calls).noneMatch(call -> call.startsWith("probe"));
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .as("stopped, never removed")
                .anyMatch(line -> line.contains("podman stop"))
                .noneMatch(line -> line.contains("podman rm") || line.contains("podman start"));
    }

    @Test
    void theEnforcementOfTheseTestsRefusesToChangeTheBlockOfATaskWithNoProcess() throws Exception {
        // Its handle is handed out for any task, so a check of the loaded rules passes; a change
        // to the block of one with no namespace did nothing and said nothing, and a test of a
        // grant or a withdrawal could pass for a change never made.
        final PoreloContext context = task("Exited (0)");
        final org.fuin.porelo.shield.Enforced handle =
                context.enforcement().enforced(CONTAINER).orElseThrow();
        final org.fuin.porelo.shield.Destination destination =
                org.fuin.porelo.shield.Destination.host("192.0.2.1");

        assertThatThrownBy(() -> handle.allow(destination))
                .isInstanceOf(org.fuin.porelo.shield.EnforcementException.class)
                .hasMessage(CONTAINER + " is not running, so its block cannot be changed");
        assertThatThrownBy(() -> handle.withdraw(destination))
                .isInstanceOf(org.fuin.porelo.shield.EnforcementException.class)
                .hasMessage(CONTAINER + " is not running, so its block cannot be changed");
    }

    @Test
    void aTaskMadeWithTheRulesOfAnEarlierFormIsRefusedAndNeverStarted() throws Exception {
        // Its rules stand on another hook, so this Porelo's comparison could not judge them.
        final PoreloContext context =
                enforcedTask("Exited (0)", org.fuin.porelo.runtime.TestRuntimes.HOLDING)
                        .withEnforcement(any -> new RecordingEnforcement(dir));
        final Path sidecar =
                context.paths().tasks().containerState(CONTAINER).resolve("sidecar.json");
        Files.writeString(
                sidecar,
                Files.readString(sidecar)
                        .replaceAll("\"network\"\\s*:\\s*\"[^\"]*\"", "\"network\":\"by-name\""));
        assertThat(Sidecar.readFrom(sidecar).network()).isEqualTo("by-name");
        final int asked = runner.lines().size();

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.problems())
                .anyMatch(line -> line.contains("was made with an earlier form of its network"));
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aTaskNotFoundRunningWhenItsRulesAreComparedIsRefusedAsNotRunning() throws Exception {
        final RecordingEnforcement enforcement = new RecordingEnforcement(dir);
        enforcement.running = false;
        final PoreloContext context =
                enforcedTask("Up 4 minutes", org.fuin.porelo.runtime.TestRuntimes.HOLDING)
                        .withEnforcement(any -> enforcement);

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome())
                .as("never reported as verified")
                .isEqualTo(TaskControl.Outcome.EGRESS_RULES_DIFFER);
        assertThat(resumed.problems()).anyMatch(line -> line.contains("is not running"));
    }

    @Test
    void aProcessThatChangedUnderTheListingIsARefusalNotAnInternalError() throws Exception {
        final RecordingEnforcement enforcement = new RecordingEnforcement(dir);
        enforcement.unverifiable = "the process of " + CONTAINER + " is not the one that started";
        final PoreloContext context =
                enforcedTask("Exited (0)", org.fuin.porelo.runtime.TestRuntimes.HOLDING)
                        .withEnforcement(any -> enforcement);

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.EGRESS_RULES_DIFFER);
        assertThat(resumed.problems())
                .anyMatch(line -> line.contains("could not be verified: the process of"));
    }

    @Test
    void aTaskARestartTookAndNothingSavedIsSaidSo() throws Exception {
        final PoreloContext context = task("Exited (0)");
        TaskRecordArchive.deleteTree(context.paths().tasks().containerState(CONTAINER));

        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.PREDATES_RESTART);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"folder gone", "file gone", "half written"})
    void aCertifiedTaskComesBackWithTheProgramThatSignsItsCommits(final String left)
            throws Exception {
        // Harm: the container mounts it, so without it no start after the machine's restart works.
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        Files.writeString(
                state.resolve(org.fuin.porelo.app.model.TaskState.CERTIFIERS), "a certifier\n");
        if ("folder gone".equals(left)) {
            new org.fuin.porelo.app.model.TaskState(context).save(CONTAINER);
            TaskRecordArchive.deleteTree(state);
        } else if ("half written".equals(left)) {
            Files.writeString(
                    state.resolve(org.fuin.porelo.app.signing.SigningShim.FILE), "#!/bin/");
        }

        comesUp();
        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome())
                .as("%s", resumed.problems())
                .isEqualTo(TaskControl.Outcome.RESUMED);
        assertThat(state.resolve(org.fuin.porelo.app.signing.SigningShim.FILE))
                .as("what the container mounts")
                .isExecutable()
                .hasContent(org.fuin.porelo.app.signing.SigningShim.text(context.limits()));
    }

    @Test
    void aSavedWatcherOfTodaysFormResumesWithEveryValueReplaced() throws Exception {
        final PoreloContext base = task("Exited (0)");
        final TaskPid now = new TaskPid(4242, 4711L);
        final var processes = new TaskProcessFixture(now, () -> true);
        final PoreloContext context = processes.on(base);
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path helpers = dir.resolve("helpers");
        HelperStandIn.write(helpers, true);
        // Writes the words it was started with, then is the stand-in: a helper's own words are
        // gone once it runs, since the stand-in execs.
        final Path standIn = helpers.resolve("telling-stand-in");
        Files.writeString(
                standIn,
                "#!/bin/sh\nprintf '%s\\n' \"$@\" > \"$0.$$.words\"\n"
                        + HelperStandIn.lines(HelperStandIn.registry(helpers), true));
        Files.setPosixFilePermissions(
                standIn, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String before = "2026-01-01T00:00:00Z";
        // Each as its writer saves it today, with the stand-in for the program it starts.
        final List<String> watcher =
                List.of(
                        standIn.toString(),
                        "shield",
                        "watch",
                        "--project",
                        "uc",
                        "--task",
                        "shell-1",
                        "--pid",
                        "11",
                        "--pid-started",
                        before,
                        "--container",
                        CONTAINER,
                        "--events",
                        state.resolve("events.jsonl").toString(),
                        "--socket",
                        state.resolve("clearance.sock").toString(),
                        "--journal",
                        dir.resolve("clearance.jsonl").toString(),
                        "--pid-file",
                        state.resolve("watcher.pid").toString(),
                        "--deny-all");
        new TaskHelpers(
                        List.of(
                                services(context),
                                new TaskHelpers.Helper(
                                        "watcher", watcher, Map.of(), TaskHelpers.AFTER)))
                .writeTo(state);
        try {
            final var resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome())
                    .as("%s", resumed.problems())
                    .isEqualTo(TaskControl.Outcome.RESUMED);
            final List<List<String>> started = new java.util.ArrayList<>();
            try (var words = Files.list(helpers)) {
                for (final Path each :
                        words.filter(path -> path.toString().endsWith(".words")).toList()) {
                    started.add(Files.readAllLines(each));
                }
            }
            assertThat(started).hasSize(1);
            assertThat(started)
                    .as("no word of the earlier run is left")
                    .allSatisfy(
                            words ->
                                    assertThat(words)
                                            .doesNotContain("11", before)
                                            .containsSequence("--pid-started", now.format()));
            assertThat(started)
                    .anySatisfy(
                            words ->
                                    assertThat(words)
                                            .containsSequence("--pid", "4242")
                                            .containsSequence("--container", CONTAINER));
        } finally {
            HelperStandIn.stop(helpers);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"relay", "repository-relay"})
    void aTaskRecordedWithARelayIsRefusedBeforeAnythingStarts(final String relay) throws Exception {
        // Harm: the task comes back and calls a socket or a port that nothing serves any more.
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path helpers = dir.resolve("helpers");
        final Path standIn = HelperStandIn.write(helpers, true);
        new TaskHelpers(
                        List.of(
                                services(context),
                                new TaskHelpers.Helper(
                                        relay,
                                        List.of(standIn.toString(), "vault", "relay"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.GUARANTEE_MISSING);
        assertThat(resumed.problems()).singleElement().asString().contains("earlier form");
        assertThat(HelperStandIn.started(helpers)).as("never started").isZero();
        nothingStarted();
    }

    @Test
    void aSavedBuildWatchResumesFollowingTheNewRunAndNotTheEarlierOne() throws Exception {
        final PoreloContext base = task("Exited (0)");
        final TaskPid now = new TaskPid(4242, 4711L);
        final var processes = new TaskProcessFixture(now, () -> true);
        final PoreloContext context = processes.on(base);
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path helpers = dir.resolve("helpers");
        HelperStandIn.write(helpers, true);
        final Path standIn = helpers.resolve("telling-stand-in");
        Files.writeString(
                standIn,
                "#!/bin/sh\nprintf '%s\\n' \"$@\" > \"$0.$$.words\"\n"
                        + HelperStandIn.lines(HelperStandIn.registry(helpers), true));
        Files.setPosixFilePermissions(
                standIn, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String earlier = "--run=" + ID + "/11/2026-01-01T00:00:00Z";
        // As the start saves it, bound to the run it was started for.
        new TaskHelpers(
                        List.of(
                                services(context),
                                new TaskHelpers.Helper(
                                        org.fuin.porelo.app.model.TaskBuilds.HELPER,
                                        List.of(
                                                standIn.toString(),
                                                "task",
                                                "watch-builds",
                                                CONTAINER,
                                                "--branch",
                                                "porelo/shell-1",
                                                earlier,
                                                "--pid-file",
                                                state.resolve("builds.pid").toString()),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);
        try {
            final var resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome())
                    .as("%s", resumed.problems())
                    .isEqualTo(TaskControl.Outcome.RESUMED);
            final List<List<String>> started = new java.util.ArrayList<>();
            try (var words = Files.list(helpers)) {
                for (final Path each :
                        words.filter(path -> path.toString().endsWith(".words")).toList()) {
                    started.add(Files.readAllLines(each));
                }
            }
            assertThat(started)
                    .singleElement()
                    .satisfies(
                            words ->
                                    assertThat(words)
                                            .doesNotContain(earlier)
                                            .contains("--run=" + processes.mark.value())
                                            .containsSequence("--branch", "porelo/shell-1"));
        } finally {
            HelperStandIn.stop(helpers);
        }
    }

    @Test
    void recordedNamespaceHelpersWithoutAStartInstantRequireAFreshStart() throws Exception {
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "watcher",
                                        List.of("unused", "--pid", "11"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);
        final int before = runner.lines().size();

        final var resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
        assertThat(resumed.problems()).anyMatch(problem -> problem.contains("fresh start"));
        assertThat(runner.lines().subList(before, runner.lines().size()))
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aSavedNamespaceHelperWithoutAStartInstantIsRefusedBeforeAnythingIsPutBack()
            throws Exception {
        // A restart emptied the runtime directory: the refusal comes before the saved files and
        // tokens are put back, so a task that cannot come back is left as the restart left it.
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "watcher",
                                        List.of("unused", "--pid", "11"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);
        new org.fuin.porelo.app.model.TaskState(context).save(CONTAINER);
        TaskRecordArchive.deleteTree(state);
        final int before = runner.lines().size();

        final var resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
        assertThat(resumed.problems()).anyMatch(problem -> problem.contains("fresh start"));
        assertThat(state).as("nothing of the saved state was put back").doesNotExist();
        assertThat(runner.lines().subList(before, runner.lines().size()))
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aResumeRefusesAReusedPidBeforeStartingAHelperOfTheRun() throws Exception {
        resumedHelpers(false);
    }

    @Test
    void aResumeAsksOnceMoreForTheRunBeforeAHelperOfItStarts() throws Exception {
        resumedHelpers(true);
    }

    private void resumedHelpers(final boolean holding) throws Exception {
        final PoreloContext base = task("Exited (0)");
        final var processes = new TaskProcessFixture(new TaskPid(4242, 1L), () -> holding);
        final PoreloContext context = processes.on(base);
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path helpers = dir.resolve("helpers");
        final Path standIn = HelperStandIn.write(helpers, true);
        final List<TaskHelpers.Helper> recorded = new java.util.ArrayList<>();
        recorded.add(services(context));
        recorded.add(
                new TaskHelpers.Helper(
                        "watcher",
                        List.of(
                                standIn.toString(),
                                "--pid",
                                "11",
                                "--pid-started",
                                "old",
                                "--pid-file",
                                state.resolve("watcher.pid").toString()),
                        Map.of(),
                        TaskHelpers.AFTER));
        new TaskHelpers(recorded).writeTo(state);
        try {
            final var resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome())
                    .as("%s", resumed.problems())
                    .isEqualTo(
                            holding
                                    ? TaskControl.Outcome.RESUMED
                                    : TaskControl.Outcome.HELPERS_INCOMPLETE);
            assertThat(HelperStandIn.started(helpers)).isEqualTo(holding ? 1 : 0);
            assertThat(processes.calls)
                    .as("asked before its start")
                    .containsExactly("markOf " + CONTAINER, "ask");
            if (!holding) {
                assertThat(resumed.problems()).anyMatch(problem -> problem.contains("no longer"));
            }
        } finally {
            HelperStandIn.stop(helpers);
        }
    }

    private static int freePort() throws Exception {
        try (java.net.ServerSocket free = new java.net.ServerSocket(0, 1, LOOPBACK)) {
            return free.getLocalPort();
        }
    }

    private static final char[] PASSPHRASE = "a-test-passphrase".toCharArray();

    /** Where the stand-ins of the task's credential broker are. */
    private Path brokerStandIns() {
        return dir.resolve("broker");
    }

    /** The task's credential broker as its start records it, for one account and one route. */
    private TaskHelpers.Helper broker(final Path state, final int port) throws Exception {
        return new TaskHelpers.Helper(
                "vault",
                List.of(
                        HelperStandIn.write(brokerStandIns(), true).toString(),
                        "--pid-file",
                        state.resolve("vault.pid").toString(),
                        "--credential",
                        "an-account",
                        "--route",
                        "a-service=https://service.example",
                        "--port",
                        String.valueOf(port)),
                Map.of(),
                TaskHelpers.BEFORE);
    }

    /** A stopped task with its network's services and a broker, its token files not there. */
    private PoreloContext brokered(final PoreloContext context) throws Exception {
        final Path state = context.paths().tasks().containerState(CONTAINER);
        new TaskHelpers(List.of(services(context), broker(state, freePort()))).writeTo(state);
        runner.answering("/bin/cat /etc/hosts", "169.254.1.2\thost.containers.internal\n");
        comesUp();
        return context;
    }

    private static Path accountToken(final Path state) {
        return state.resolve(TaskSecrets.PROVIDER_FILE);
    }

    private static Path routeToken(final Path state) {
        return state.resolve(TaskSecrets.ROUTES_DIRECTORY).resolve("a-service.token");
    }

    private static void bothTokens(final Path state) throws Exception {
        Files.writeString(accountToken(state), "account-token");
        Files.createDirectories(state.resolve(TaskSecrets.ROUTES_DIRECTORY));
        Files.writeString(routeToken(state), "route-token");
    }

    /** The context with a vault that is open and keeps the tokens given for the task. */
    private PoreloContext keeping(final PoreloContext context, final TaskSecrets.Tokens tokens)
            throws Exception {
        final PoreloContext open = context.asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(open.vault().path().getParent());
        open.vault().write(Map.of(), PASSPHRASE.clone());
        assertThat(open.openerAsking(false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .isPresent();
        assertThat(new TaskSecrets(open).keep(CONTAINER, tokens, java.util.Set.of(CONTAINER)))
                .isEmpty();
        return open;
    }

    private void nothingStarted() throws Exception {
        assertThat(HelperStandIn.started(brokerStandIns())).as("its broker").isZero();
        assertThat(HelperStandIn.started(network())).as("its resolver and proxy").isZero();
        assertThat(runner.lines()).noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aTaskWithABrokerComesBackOnItsRecordedPortAndLeavesItsTokensAsTheyAre() throws Exception {
        final PoreloContext context = brokered(task("Exited (0)"));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        bothTokens(state);
        final Object account = Files.getAttribute(accountToken(state), "unix:ino");
        final Object route = Files.getAttribute(routeToken(state), "unix:ino");
        final List<String> recorded = TaskHelpers.readFrom(state).helpers().getLast().command();
        try {
            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome())
                    .as("%s", resumed.problems())
                    .isEqualTo(TaskControl.Outcome.RESUMED);
            assertThat(HelperStandIn.started(brokerStandIns())).isEqualTo(1);
            assertThat(TaskHelpers.readFrom(state).helpers().getLast().command())
                    .as("the container holds this port in its environment")
                    .isEqualTo(recorded);
            assertThat(Files.getAttribute(accountToken(state), "unix:ino")).isEqualTo(account);
            assertThat(Files.getAttribute(routeToken(state), "unix:ino")).isEqualTo(route);
        } finally {
            HelperStandIn.stop(brokerStandIns());
        }
    }

    @Test
    void aBrokersPortTakenMeanwhileRefusesTheResumeNamingItAndStartsNothing() throws Exception {
        // Harm: the task's agent sends its token to whatever program has the port now.
        final PoreloContext context = brokered(task("Exited (0)"));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        bothTokens(state);
        try (java.net.ServerSocket other = new java.net.ServerSocket(0, 1, LOOPBACK)) {
            new TaskHelpers(List.of(services(context), broker(state, other.getLocalPort())))
                    .writeTo(state);

            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
            assertThat(resumed.problems())
                    .singleElement()
                    .asString()
                    .contains(
                            "port " + other.getLocalPort(), "credential broker", "another program");
            nothingStarted();
        }
    }

    @Test
    void aBrokersPortThatAnotherRunningTaskHasRefusesTheResumeNamingThatTask() throws Exception {
        // Harm: two brokers of one account share the port without a word, and each task's token
        // reaches the other's.
        final PoreloContext context = brokered(task("Exited (0)"));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        bothTokens(state);
        final int port = freePort();
        new TaskHelpers(List.of(services(context), broker(state, port))).writeTo(state);
        final String name = "porelo-other_one";
        final Path other = context.paths().tasks().containerState(name);
        Files.createDirectories(other);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "ports",
                                        List.of("porelo", "--tcp", String.valueOf(port)),
                                        Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(other);
        org.fuin.porelo.wire.HelperPid.record(other.resolve("ports.pid"));

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
        assertThat(resumed.problems())
                .singleElement()
                .asString()
                .contains("port " + port, "credential broker", "the running task " + name);
        nothingStarted();
    }

    @Test
    void aBrokeredTaskIsNotResumedWhereItsRuntimeGivesNoWayToThisHost() throws Exception {
        final PoreloContext context = brokered(task("Exited (0)"));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final PoreloContext without =
                context.withRuntimes(
                        settings -> withoutHost(TestRuntimes.PODMAN.runtime(settings)));

        final TaskControl.Resumed resumed = new TaskResumer(without).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.GUARANTEE_MISSING);
        assertThat(resumed.problems())
                .singleElement()
                .asString()
                .contains("a task with a brokered credential");
        assertThat(accountToken(state)).as("nothing was put back").doesNotExist();
        nothingStarted();
    }

    /** The runtime given, but for its role of reaching this host. */
    private static ContainerRuntime withoutHost(final ContainerRuntime runtime) {
        return (ContainerRuntime)
                java.lang.reflect.Proxy.newProxyInstance(
                        ContainerRuntime.class.getClassLoader(),
                        new Class<?>[] {ContainerRuntime.class},
                        (proxy, method, arguments) -> {
                            if ("host".equals(method.getName())) {
                                return java.util.Optional.empty();
                            }
                            try {
                                return method.invoke(runtime, arguments);
                            } catch (final java.lang.reflect.InvocationTargetException ex) {
                                throw ex.getCause();
                            }
                        });
    }

    @Test
    void aTaskWhoseBrokerHasNoRecordedPortIsRefusedNamingTheWayToItsFiles() throws Exception {
        final PoreloContext context = brokered(task("Exited (0)"));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        bothTokens(state);
        final List<String> command = broker(state, 1).command();
        new TaskHelpers(
                        List.of(
                                services(context),
                                new TaskHelpers.Helper(
                                        "vault",
                                        command.subList(0, command.indexOf("--port")),
                                        Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(state);

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isNotEqualTo(TaskControl.Outcome.RESUMED);
        assertThat(resumed.problems()).anyMatch(said -> said.contains("earlier form"));
        nothingStarted();
    }

    @Test
    void aMissingOrEmptyTokenFileIsPutBackFromTheVaultBeforeTheBrokerStarts() throws Exception {
        // Harm: a broker that makes a token anew answers to one the container does not hold.
        final PoreloContext context =
                keeping(
                        brokered(task("Exited (0)")),
                        new TaskSecrets.Tokens(
                                null, "account-token", Map.of("a-service", "route-token")));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        Files.writeString(accountToken(state), "");
        try {
            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome())
                    .as("%s", resumed.problems())
                    .isEqualTo(TaskControl.Outcome.RESUMED);
            assertThat(accountToken(state)).hasContent("account-token");
            assertThat(routeToken(state)).hasContent("route-token");
            assertThat(Files.getPosixFilePermissions(routeToken(state)))
                    .isEqualTo(
                            java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } finally {
            context.forgetTyped();
            HelperStandIn.stop(brokerStandIns());
        }
    }

    @Test
    void aMissingTokenTheVaultDoesNotKeepRefusesTheResumeNamingItAndChangesNothing()
            throws Exception {
        final PoreloContext context =
                keeping(
                        brokered(task("Exited (0)")),
                        new TaskSecrets.Tokens(null, "account-token"));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Map<Path, String> before = contents(state);
        try {
            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.TOKENS_NOT_KEPT);
            assertThat(resumed.problems())
                    .as("the one that is lost, not the one the vault keeps")
                    .singleElement()
                    .asString()
                    .contains("'a-service'", routeToken(state).toString())
                    .doesNotContain("account-token");
            assertThat(contents(state)).as("not even the other one put back").isEqualTo(before);
            nothingStarted();
        } finally {
            context.forgetTyped();
        }
    }

    @Test
    void aMissingTokenBehindAShutVaultAsksForTheVaultNamingTheToken() throws Exception {
        final PoreloContext context = brokered(task("Exited (0)"));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        bothTokens(state);
        Files.delete(accountToken(state));
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), PASSPHRASE.clone());

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.NEEDS_VAULT);
        assertThat(resumed.problems())
                .singleElement()
                .asString()
                .contains("'an-account'", accountToken(state).toString());
        nothingStarted();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "'127.0.0.1 localhost', 0, no host.containers.internal entry",
        "'10.0.2.2 host.containers.internal', 0, 10.0.2.2",
        "'', 1, could not be read (exit code 1)"
    })
    void aResumedTaskThatDoesNotReachItsBrokerIsStoppedAndSaysWhy(
            final String hosts, final int code, final String why) throws Exception {
        // Harm: the task is handed back, and every call of its agent fails with no word of why.
        final PoreloContext context = brokered(task("Exited (0)"));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        bothTokens(state);
        if (code == 0) {
            runner.answering("/bin/cat /etc/hosts", hosts + "\n");
        } else {
            runner.failing("/bin/cat /etc/hosts", code, "refused");
        }
        try {
            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
            assertThat(resumed.problems())
                    .anyMatch(said -> said.contains(why) && said.contains("credential broker"));
            assertThat(runner.lines()).anyMatch(line -> line.contains("podman stop"));
            assertThat(state.resolve("vault.pid")).as("its broker ended with it").doesNotExist();
            assertThat(runner.lines())
                    .as("nothing was put into the container")
                    .filteredOn(line -> line.contains("podman exec"))
                    .singleElement()
                    .asString()
                    .contains("/etc/hosts");
        } finally {
            HelperStandIn.stop(brokerStandIns());
        }
    }

    @Test
    void aBrokersTokenIsLostWhereOneOfItsCredentialsWasNotKept() throws Exception {
        final TaskHelpers brokered = new TaskHelpers(List.of(broker(dir, 1)));

        assertThat(TaskResumer.tokensLost(brokered, new TaskSecrets.Tokens(null, "marker")))
                .as("the route's is missing")
                .isTrue();
        assertThat(
                        TaskResumer.tokensLost(
                                brokered,
                                new TaskSecrets.Tokens(null, null, Map.of("a-service", "marker"))))
                .as("the account's is missing")
                .isTrue();
        assertThat(
                        TaskResumer.tokensLost(
                                brokered,
                                new TaskSecrets.Tokens(
                                        null, "marker", Map.of("a-service", "marker"))))
                .isFalse();
    }

    @Test
    void aTokenIsLostOnlyWhereASavedHelperNeedsIt() {
        final TaskHelpers gated =
                new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        List.of("echo", "marker"),
                                        Map.of(),
                                        TaskHelpers.AFTER)));

        assertThat(TaskResumer.tokensLost(gated, new TaskSecrets.Tokens(null, null))).isTrue();
        assertThat(TaskResumer.tokensLost(gated, new TaskSecrets.Tokens("marker", null))).isFalse();
        assertThat(
                        TaskResumer.tokensLost(
                                new TaskHelpers(List.of()), new TaskSecrets.Tokens(null, null)))
                .isFalse();
    }

    private static final String REPOSITORY_TOKEN = "marker-of-the-repositories";

    /** The task's package repository broker as its start records it. */
    private TaskHelpers.Helper repositoryBroker(final Path state, final int port) throws Exception {
        final Path directory = Files.createDirectories(brokerStandIns());
        final Path program = directory.resolve("telling-repositories");
        Files.writeString(
                program,
                "#!/bin/sh\nprintf '%s\\n' \"$@\" > '"
                        + words()
                        + "'\n"
                        + HelperStandIn.lines(HelperStandIn.registry(directory), true));
        Files.setPosixFilePermissions(
                program, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return new TaskHelpers.Helper(
                "repository",
                List.of(
                        program.toString(),
                        "--port",
                        String.valueOf(port),
                        "--token-file",
                        repositoryToken(state).toString(),
                        "--pid-file",
                        state.resolve("repository.pid").toString(),
                        "--repository",
                        "corp=corp-nexus|https://repo.example.org/maven/"),
                Map.of(),
                TaskHelpers.BEFORE);
    }

    /** What the stand-in for the repository broker was started with, a word a line. */
    private Path words() {
        return dir.resolve("repository.words");
    }

    private static Path repositoryToken(final Path state) {
        return state.resolve(TaskSecrets.REPOSITORY_FILE);
    }

    /** A stopped task that has a package repository broker and no other, its token not there. */
    private PoreloContext withRepositories(final PoreloContext context, final int port)
            throws Exception {
        final Path state = context.paths().tasks().containerState(CONTAINER);
        new TaskHelpers(List.of(services(context), repositoryBroker(state, port))).writeTo(state);
        runner.answering("/bin/cat /etc/hosts", "169.254.1.2\thost.containers.internal\n");
        comesUp();
        return context;
    }

    @Test
    void aTasksRepositoriesComeBackAtTheirPortWithTheirToken() throws Exception {
        // Harm: the settings in the container name an address that nothing answers any more.
        final int port = freePort();
        final PoreloContext context = withRepositories(task("Exited (0)"), port);
        final Path state = context.paths().tasks().containerState(CONTAINER);
        Files.writeString(repositoryToken(state), REPOSITORY_TOKEN);
        try {
            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome())
                    .as("%s", resumed.problems())
                    .isEqualTo(TaskControl.Outcome.RESUMED);
            assertThat(HelperStandIn.started(brokerStandIns())).isEqualTo(1);
            assertThat(Files.readAllLines(words()))
                    .containsSequence("--port", String.valueOf(port))
                    .containsSequence("--token-file", repositoryToken(state).toString())
                    .contains("--reuse-token");
            assertThat(repositoryToken(state)).hasContent(REPOSITORY_TOKEN);
        } finally {
            HelperStandIn.stop(brokerStandIns());
        }
    }

    @Test
    void aMissingTokenOfTheRepositoriesIsPutBackFromTheVault() throws Exception {
        final PoreloContext context =
                keeping(
                        withRepositories(task("Exited (0)"), freePort()),
                        new TaskSecrets.Tokens(null, null, Map.of(), REPOSITORY_TOKEN));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        try {
            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome())
                    .as("%s", resumed.problems())
                    .isEqualTo(TaskControl.Outcome.RESUMED);
            assertThat(repositoryToken(state)).hasContent(REPOSITORY_TOKEN);
            assertThat(Files.getPosixFilePermissions(repositoryToken(state)))
                    .isEqualTo(
                            java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } finally {
            context.forgetTyped();
            HelperStandIn.stop(brokerStandIns());
        }
    }

    @Test
    void aLostTokenOfTheRepositoriesRefusesTheResumeAndStartsNothing() throws Exception {
        final PoreloContext context =
                keeping(
                        withRepositories(task("Exited (0)"), freePort()),
                        new TaskSecrets.Tokens("gate-token", null));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        try {
            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.TOKENS_NOT_KEPT);
            assertThat(resumed.problems())
                    .singleElement()
                    .asString()
                    .contains("package repositories", repositoryToken(state).toString());
            nothingStarted();
        } finally {
            context.forgetTyped();
        }
    }

    @Test
    void aTaskWithRepositoriesIsNotResumedWhereItsRuntimeGivesNoWayToThisHost() throws Exception {
        final PoreloContext context =
                withRepositories(task("Exited (0)"), freePort())
                        .withRuntimes(
                                settings -> withoutHost(TestRuntimes.PODMAN.runtime(settings)));

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.GUARANTEE_MISSING);
        nothingStarted();
    }

    @Test
    void aResumedTaskThatDoesNotReachItsRepositoriesIsStoppedAndSaysWhich() throws Exception {
        final PoreloContext context = withRepositories(task("Exited (0)"), freePort());
        final Path state = context.paths().tasks().containerState(CONTAINER);
        Files.writeString(repositoryToken(state), REPOSITORY_TOKEN);
        runner.answering("/bin/cat /etc/hosts", "127.0.0.1 localhost\n");
        try {
            final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
            assertThat(resumed.problems())
                    .anyMatch(said -> said.contains("package repository broker"));
            assertThat(runner.lines()).anyMatch(line -> line.contains("podman stop"));
        } finally {
            HelperStandIn.stop(brokerStandIns());
        }
    }

    /** The task's work record and its lines in the log, as a start and a stop leave them. */
    private static TaskRunRecords stoppedOnce(final PoreloContext context) throws Exception {
        final TaskRunRecords records = new TaskRunRecords(context);
        records.started(CONTAINER, "uc", null, Map.of(), "an-agent", null, "default");
        records.stopped(CONTAINER);
        return records;
    }

    private static long runsBegun(final PoreloContext context) throws Exception {
        return org.fuin.porelo.app.base.EventLog.of(context).entries(null).stream()
                .filter(line -> "run-started".equals(line.get("kind")))
                .count();
    }

    /** Harm: a run that never was would be counted, and stay open in the log. */
    @Test
    void aResumeThatTakesItsTaskDownAgainOpensNoRun() throws Exception {
        final java.util.concurrent.atomic.AtomicBoolean holds =
                new java.util.concurrent.atomic.AtomicBoolean();
        final PoreloContext context =
                task(
                        "Exited (0)",
                        (container, target, listening) ->
                                holds.get()
                                        ? new org.fuin.porelo.runtime.container.ProbeResult.Holds()
                                        : new org.fuin.porelo.runtime.container.ProbeResult.Open(
                                                "169.254.1.2:41234"));
        final TaskRunRecords records = stoppedOnce(context);
        comesUp();

        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.BLOCK_OPEN);

        assertThat(runsBegun(context)).as("its first run alone").isEqualTo(1);
        assertThat(records.since("uc", java.time.Instant.EPOCH).getFirst())
                .containsEntry("end", "stopped");

        holds.set(true);
        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.RESUMED);
        assertThat(runsBegun(context)).as("one that worked opens one").isEqualTo(2);
    }

    /** Harm: resuming a task whose run ended while it stayed up would begin a run nobody runs. */
    @Test
    void aResumeOfATaskThatIsUpOpensNoRun() throws Exception {
        final PoreloContext context = task("Up 4 minutes");
        final TaskRunRecords records = new TaskRunRecords(context);
        records.started(CONTAINER, "uc", null, Map.of(), "an-agent", null, "default");
        records.runSettled(CONTAINER, 0, false);

        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.ALREADY_RUNNING);

        assertThat(runsBegun(context)).isEqualTo(1);
        assertThat(records.since("uc", java.time.Instant.EPOCH).getFirst())
                .containsEntry("end", "done");
    }

    /** Harm: a full disk would keep a person from the task they brought back. */
    @Test
    void aRunThatCannotBeRecordedIsSaidAndLeavesTheTaskUp() throws Exception {
        final PoreloContext context = task("Exited (0)");
        stoppedOnce(context);
        final Path file = context.paths().tasks().workRecord(CONTAINER);
        // Where the write stages its file: a directory there cannot be written, whoever runs this.
        Files.createDirectory(file.resolveSibling(file.getFileName() + ".new"));
        comesUp();
        final int asked = runner.lines().size();
        final java.io.ByteArrayOutputStream printed = new java.io.ByteArrayOutputStream();
        final java.io.PrintStream original = System.err;
        final TaskControl.Resumed resumed;
        System.setErr(
                new java.io.PrintStream(printed, true, java.nio.charset.StandardCharsets.UTF_8));
        try {
            resumed = new TaskResumer(context).resume(CONTAINER);
        } finally {
            System.setErr(original);
        }

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.RESUMED);
        assertThat(printed.toString(java.nio.charset.StandardCharsets.UTF_8))
                .contains("porelo: the new run of " + CONTAINER + " was not recorded: ");
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .anyMatch(line -> line.startsWith("podman start"))
                .noneMatch(line -> line.startsWith("podman stop"));
    }
}
