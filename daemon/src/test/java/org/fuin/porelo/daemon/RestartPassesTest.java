package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.RestartReturns;
import org.fuin.porelo.app.task.StartsHolds;
import org.fuin.porelo.contracts.daemon.common.NoSuchTask;
import org.fuin.porelo.contracts.daemon.common.VaultLocked;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartsHeld;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.RecordedHere;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Pins how the daemon brings back what a restart of the host interrupted: a task is back once its
 * run began, a refusal that may clear leaves it waiting, one pass runs at a time, only the person's
 * server makes the passes, and a restart's lift over the daemon starts one where an emergency
 * stop's starts none.
 */
class RestartPassesTest {

    private static final String NIGHT = "porelo-p-night";

    private static final String OTHER_BOOT = "66666666-7777-8888-9999-000000000000";

    @TempDir Path dir;

    @Test
    void aTaskIsBackOnceItsRunBeganAndNotWhenTheRunEnds() throws Exception {
        final PoreloContext context = context();
        final CountDownLatch runEnds = new CountDownLatch(1);
        final RestartPasses passes =
                new RestartPasses(
                        context,
                        (parameters, replies, begun) -> {
                            begun.run();
                            try {
                                // The agent's whole run: nothing waits for it.
                                runEnds.await(30, TimeUnit.SECONDS);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                        });
        try {
            final RestartReturns.Outcome outcome = passes.started(night(context));

            assertThat(outcome).isEqualTo(new RestartReturns.Outcome(true, ""));
        } finally {
            runEnds.countDown();
        }
    }

    @Test
    void aStartThatEndsBeforeAnyRunIsReadFromItsAnswer() throws Exception {
        final PoreloContext context = context();

        assertThat(
                        outcomeOf(
                                        context,
                                        (parameters, replies, begun) -> {
                                            throw new StartsHeld(List.of());
                                        })
                                .later())
                .as("another hold may clear")
                .isTrue();
        assertThat(
                        outcomeOf(
                                        context,
                                        (parameters, replies, begun) -> {
                                            throw new VaultLocked();
                                        })
                                .later())
                .as("a locked vault may clear")
                .isTrue();
        assertThat(
                        outcomeOf(
                                context,
                                (parameters, replies, begun) ->
                                        replies.last(
                                                StartAnswer.builder()
                                                        .exitCode(69L)
                                                        .reason("vault_locked")
                                                        .output(List.of())
                                                        .build())))
                .as("the same, answered as a value")
                .matches(RestartReturns.Outcome::later);
        // Harm: a task a restart ended stays down for good, though a stopped one made room for it.
        assertThat(
                        outcomeOf(
                                context,
                                (parameters, replies, begun) ->
                                        replies.last(
                                                StartAnswer.builder()
                                                        .exitCode(75L)
                                                        .reason("memory_short")
                                                        .output(List.of())
                                                        .build())))
                .as("memory that is short may be free once a task was stopped")
                .matches(RestartReturns.Outcome::later);
        final RestartReturns.Outcome refused =
                outcomeOf(
                        context,
                        (parameters, replies, begun) -> {
                            throw new NoSuchTask(NIGHT);
                        });
        assertThat(refused.back()).isFalse();
        assertThat(refused.later()).as("any other refusal is not tried again").isFalse();
        assertThat(refused.why()).as("the reason, as a person is told").contains(NIGHT);
        assertThat(
                        outcomeOf(
                                context,
                                (parameters, replies, begun) ->
                                        replies.last(
                                                StartAnswer.builder()
                                                        .exitCode(0L)
                                                        .action("RUNNING")
                                                        .output(List.of())
                                                        .build())))
                .as("up already, by another start")
                .isEqualTo(new RestartReturns.Outcome(true, ""));
        assertThat(
                        outcomeOf(
                                context,
                                (parameters, replies, begun) ->
                                        replies.last(
                                                StartAnswer.builder()
                                                        .exitCode(0L)
                                                        .action("RESUME")
                                                        .output(List.of())
                                                        .build())))
                .as("up with no agent run: nothing came back")
                .matches(outcome -> !outcome.back() && !outcome.later());
    }

    @Test
    void aPassRunsAtASweepAndBringsATaskBackAfterTheUnlock() throws Exception {
        final PoreloContext context = lifted();
        final AtomicInteger starts = new AtomicInteger();
        final RestartPasses passes =
                new RestartPasses(
                        context,
                        (parameters, replies, begun) -> {
                            starts.incrementAndGet();
                            begun.run();
                        });
        try {
            // The vault is locked: the task waits.
            Files.writeString(vaultFile(context), "locked");
            new org.fuin.porelo.app.taskstate.TaskHelpers(
                            List.of(
                                    new org.fuin.porelo.app.taskstate.TaskHelpers.Helper(
                                            "gate",
                                            List.of("echo", "marker"),
                                            Map.of(),
                                            org.fuin.porelo.app.taskstate.TaskHelpers.BEFORE)))
                    .writeTo(context.paths().tasks().taskRecord(NIGHT));
            passes.nudge();
            settled(passes);
            assertThat(starts).hasValue(0);

            Files.delete(vaultFile(context));
            passes.nudge();
            settled(passes);

            assertThat(starts).as("the sweep brought it back").hasValue(1);
            assertThat(
                            new RestartReturns(context)
                                    .standings(
                                            new TaskInventory(TaskInventory.Parts.of(context))
                                                    .tasks())
                                    .get(NIGHT)
                                    .state())
                    .isEqualTo(RestartReturns.State.BACK);
        } finally {
            passes.close();
        }
    }

    @Test
    void passesThatAreClosedStartNothing() throws Exception {
        final PoreloContext context = lifted();
        final AtomicInteger starts = new AtomicInteger();
        final RestartPasses passes =
                new RestartPasses(
                        context, (parameters, replies, begun) -> starts.incrementAndGet());
        passes.close();

        passes.nudge();
        Thread.sleep(200);

        assertThat(starts).hasValue(0);
    }

    @Test
    void onlyThePersonsServerBringsTasksBackAndATaskSocketNeverDoes() throws Exception {
        final PoreloContext task = lifted();
        final ReadingSweep taskSweep = new ReadingSweep(java.time.Duration.ofMinutes(10));
        final PoreloContext person = lifted(dir.resolve("person"));
        final ReadingSweep personSweep = new ReadingSweep(java.time.Duration.ofMinutes(10));
        try {
            register(task, taskSweep, false);
            register(person, personSweep, true);
            taskSweep.sweep();
            personSweep.sweep();

            // The person's server's pass found what waits and could not start it here: it is named.
            eventually(
                    () ->
                            assertThat(
                                            new RestartReturns(person)
                                                    .standings(
                                                            new TaskInventory(
                                                                            TaskInventory.Parts.of(
                                                                                    person))
                                                                    .tasks())
                                                    .get(NIGHT)
                                                    .state())
                                    .isEqualTo(RestartReturns.State.NOT_BACK));
            Thread.sleep(300);
            assertThat(
                            new RestartReturns(task)
                                    .standings(
                                            new TaskInventory(TaskInventory.Parts.of(task)).tasks())
                                    .get(NIGHT)
                                    .state())
                    .as("a task's socket made no pass")
                    .isEqualTo(RestartReturns.State.WAITING);
        } finally {
            taskSweep.close();
            personSweep.close();
        }
    }

    /** A closed porelod lets its pass finish, which writes in the folder that goes next. */
    @AfterEach
    void noPassWritesAnyMore() throws InterruptedException {
        for (final Thread thread : Thread.getAllStackTraces().keySet()) {
            if ("porelod-restart-returns".equals(thread.getName())) {
                thread.join(java.time.Duration.ofSeconds(10));
            }
        }
    }

    @Test
    void aRestartsLiftOverTheDaemonStartsThePass() throws Exception {
        final PoreloContext context = context();
        final ReadingSweep sweep = new ReadingSweep(java.time.Duration.ofMinutes(10));
        try {
            final DaemonContracts contracts = registered(context, sweep);
            assertThat(state(context))
                    .as("held until the lift")
                    .isEqualTo(RestartReturns.State.HELD);

            final List<Map<String, Object>> sent =
                    lift(
                            contracts,
                            StartsHolds.RESTART,
                            new StartsHolds(context).holds().getFirst().id());

            // The pass found what waits and could not start it here: it is named.
            eventually(() -> assertThat(state(context)).isEqualTo(RestartReturns.State.NOT_BACK));
            assertThat(sent).hasSize(1);
        } finally {
            sweep.close();
        }
    }

    @Test
    void anEmergencysLiftOverTheDaemonStartsNoPass() throws Exception {
        final PoreloContext context = context();
        final AtomicInteger passes = new AtomicInteger();
        final DaemonContracts contracts = new DaemonContracts(DaemonContracts.Rules.NONE);
        TaskCareMethods.add(
                contracts,
                new TaskCareMethods(
                        context,
                        new org.fuin.porelo.app.task.TaskControl(context),
                        passes::incrementAndGet));
        final StartsHolds holds = new StartsHolds(context);
        final String restart = holds.holds().getFirst().id();
        final StartsHolds.Hold emergency =
                java.util.Objects.requireNonNull(holds.holdEmergency("person:cli").hold());

        assertThat(lift(contracts, StartsHolds.EMERGENCY, emergency.id())).hasSize(1);
        assertThat(passes).as("passes after the emergency stop's lift").hasValue(0);

        assertThat(lift(contracts, StartsHolds.RESTART, restart)).hasSize(1);
        assertThat(passes).as("passes after the restart's lift").hasValue(1);
    }

    @Test
    void whatPorelodDoesForACommandIsInTheCommandsTrace() throws Exception {
        // Harm: a person who looks up a command that took long finds nothing of what porelod did.
        final PoreloContext context = context();
        try (RecordedHere recorded = new RecordedHere();
                DaemonSocket server =
                        PoreloDaemon.serving(context, context.paths().daemonSocket())) {
            Thread.ofVirtual().start(server);
            final String asking;
            try (Span span = recorded.span()) {
                asking = traceId(span.trace());
                assertThat(liftRestart(context)).isZero();
            }

            assertThat(
                            recorded.finished(
                                            "TaskCare/LiftStartsHold",
                                            TelemetryInMemory.Kind.SERVER)
                                    .traceId())
                    .as("the trace of porelod's own span of the call")
                    .isEqualTo(asking);
        }
    }

    @Test
    void aCallStillAnsweredWhenPorelodStopsKeepsItsSpan() throws Exception {
        // Harm: each restart of porelod loses the open lists, and what they ran hangs under
        // nothing.
        final PoreloContext context = context();
        final CountDownLatch shown = new CountDownLatch(1);
        try (RecordedHere recorded = new RecordedHere();
                DaemonSocket server =
                        PoreloDaemon.serving(context, context.paths().daemonSocket())) {
            Thread.ofVirtual().start(server);
            final Thread watching =
                    Thread.ofVirtual().start(() -> watch(context.paths().daemonSocket(), shown));
            assertThat(shown.await(30, TimeUnit.SECONDS)).as("the list is open").isTrue();

            final long since = System.nanoTime();
            PoreloDaemon.closed(server);

            assertThat(java.time.Duration.ofNanos(System.nanoTime() - since))
                    .as("the stop, which waits for no open call")
                    .isLessThan(java.time.Duration.ofSeconds(5));
            final TelemetryInMemory.FinishedSpan call =
                    recorded.finished("TaskControl/Watch", TelemetryInMemory.Kind.SERVER);
            assertThat(call).as("porelod's span of the open call").isNotNull();
            assertThat(call.attributes()).containsEntry("porelo.call.outcome", "Cancelled");
            assertThat(call.failed()).as("a stop is no failure").isFalse();
            watching.interrupt();
        }
    }

    @Test
    void aCallThatEndsAfterPorelodEndedItsSpanHasOneSpan() throws Exception {
        final PoreloContext context = context();
        final CountDownLatch shown = new CountDownLatch(1);
        final CountDownLatch goOn = new CountDownLatch(1);
        final ContractCalls.Sent<org.fuin.porelo.contracts.base.WireRecord> sent =
                new ContractCalls.Sent<>(true) {
                    @Override
                    public void more(final org.fuin.porelo.contracts.base.WireRecord answer) {
                        shown.countDown();
                        try {
                            goOn.await(30, TimeUnit.SECONDS);
                        } catch (final InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        open = false;
                    }
                };
        try (RecordedHere recorded = new RecordedHere()) {
            final var route =
                    TracedRoutes.ofPerson(
                                    registered(
                                                    context,
                                                    new ReadingSweep(
                                                            java.time.Duration.ofMinutes(10)))
                                            .routes(),
                                    context)
                            .stream()
                            .flatMap(each -> each.route("Watch").stream())
                            .findFirst()
                            .orElseThrow();
            final var call = ContractCalls.call(Callers.PERSON, route.reader(), Map.of());
            final Thread answering =
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try {
                                            route.handler().handle(call, sent);
                                        } catch (final IOException ex) {
                                            throw new java.io.UncheckedIOException(ex);
                                        }
                                    });
            assertThat(shown.await(30, TimeUnit.SECONDS)).as("the call is answered").isTrue();

            TracedRoutes.endOpen();
            goOn.countDown();

            assertThat(answering.join(java.time.Duration.ofSeconds(30))).as("it ended").isTrue();
            assertThat(recorded.spans())
                    .filteredOn(span -> span.name().equals("TaskControl/Watch"))
                    .hasSize(1);
        }
    }

    /** Keeps a list open until this thread is interrupted. */
    private static void watch(final Path socket, final CountDownLatch shown) {
        try (org.fuin.porelo.contracts.http.HttpClient client =
                org.fuin.porelo.core.process.SocketClients.of(
                        new org.fuin.porelo.contracts.http.HttpClient.Settings(
                                socket, java.time.Duration.ofSeconds(30), null))) {
            new org.fuin.porelo.contracts.daemon.taskcontrol.TaskControlClient(client)
                    .watch(
                            new org.fuin.porelo.contracts.daemon.taskcontrol.WatchRequest(),
                            org.fuin.porelo.contracts.http.Limits.none(),
                            answer -> {
                                shown.countDown();
                                return true;
                            });
        } catch (final Exception ex) {
            // The server went away, which is what the test does.
        }
    }

    @Test
    void aTaskALiftBringsBackItselfStartsInTheCommandsTrace() throws Exception {
        // Harm: with no porelod, the programs a brought back task's start runs are in no trace.
        final List<String> started = new java.util.concurrent.CopyOnWriteArrayList<>();
        final PoreloContext context =
                context(
                        dir,
                        new FakeCommandRunner() {
                            @Override
                            public CommandResult run(final Command command) {
                                if ("porelo-lift-start".equals(Thread.currentThread().getName())) {
                                    started.add(traceId(RunningTelemetry.trace()));
                                }
                                return super.run(command);
                            }
                        });
        try (RecordedHere recorded = new RecordedHere();
                Span span = recorded.span()) {
            liftRestart(context);

            assertThat(started)
                    .as("the traces of the start's programs")
                    .isNotEmpty()
                    .containsOnly(traceId(span.trace()));
        }
    }

    // Harm: after the machine's restart a task runs on without the directory its person gave it, or
    // on another one, and nobody hears why it did not come back.
    @ParameterizedTest
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void aTaskWhoseDirectoryOfTheHostIsGoneOrReplacedStaysDownAndItsPathIsSaid(
            final boolean byPorelod, final boolean replaced) throws Exception {
        final FakeCommandRunner runner = new FakeCommandRunner();
        final PoreloContext context = context(dir, runner);
        final Path shared = savedWithADirectory(context, runner);
        Files.move(shared, shared.resolveSibling("moved"));
        if (replaced) {
            Files.createDirectory(shared);
        }
        final ReadingSweep sweep = new ReadingSweep(java.time.Duration.ofMinutes(10));
        try {
            if (byPorelod) {
                lift(
                        registered(context, sweep),
                        StartsHolds.RESTART,
                        new StartsHolds(context).holds().getFirst().id());
                eventually(
                        () -> assertThat(state(context)).isEqualTo(RestartReturns.State.NOT_BACK));
            } else {
                liftRestart(context);
            }
        } finally {
            sweep.close();
        }

        final RestartReturns.Standing standing = standing(context);
        assertThat(standing.state()).isEqualTo(RestartReturns.State.NOT_BACK);
        assertThat(standing.why()).contains(shared.toString());
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman start"));
    }

    /** What a restart of the machine leaves of a task: its saved files, and no runtime ones. */
    private Path savedWithADirectory(final PoreloContext context, final FakeCommandRunner runner)
            throws IOException {
        final String id = "1".repeat(12);
        final Path bin = Files.createDirectories(context.paths().binaryDirectory());
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            Files.writeString(bin.resolve(name), "#!/bin/sh\n");
            assertThat(bin.resolve(name).toFile().setExecutable(true)).isTrue();
        }
        new org.fuin.porelo.runtime.HookInstaller(context.paths().hooksDirectory(), bin).install();
        final Path project =
                Files.writeString(
                        dir.resolve("project.yml"),
                        """
                        project:
                          name: "p"
                          security_class: "guarded"
                        image:
                          from: "ubuntu:24.04"
                        repositories:
                          r:
                            upstream: "https://forge.example.org/p/r.git"
                        """);
        Files.writeString(
                Files.createDirectories(dir.resolve("data/porelo/projects")).resolve("p"),
                project.toAbsolutePath() + "\n");
        final Path saved = context.paths().tasks().taskRecord(NIGHT);
        org.fuin.porelo.wire.Sidecar.recordId(saved, id);
        final Path runtime = context.paths().tasks().containerState(NIGHT);
        new org.fuin.porelo.wire.Sidecar(
                        org.fuin.porelo.wire.Sidecar.VERSION,
                        "p",
                        "guarded",
                        runtime.resolve("ruleset.nft").toString(),
                        "/usr/bin/porelo",
                        runtime.toString())
                .writeTo(saved.resolve("sidecar.json"));
        org.fuin.porelo.app.model.RunPlace.recordParts(
                saved, org.fuin.porelo.gate.review.TaskParts.ownWork());
        new org.fuin.porelo.app.taskstate.TaskHelpers(
                        List.of(
                                new org.fuin.porelo.app.taskstate.TaskHelpers.Helper(
                                        "egress",
                                        org.fuin.porelo.app.testsupport.NetworkServicesStandIn
                                                .recorded(runtime),
                                        Map.of(),
                                        org.fuin.porelo.app.taskstate.TaskHelpers.BEFORE)))
                .writeTo(saved);
        Files.writeString(saved.resolve("host-address"), "169.254.1.2");
        runner.answering("container inspect", id);
        runner.answering("GraphRoot", dir.resolve("storage/overlay").toString());
        runner.answering("RunRoot", dir.resolve("running").toString());
        final Path shared = Files.createDirectory(dir.toRealPath().resolve("shared"));
        try (var pinned =
                org.fuin.porelo.app.taskstate.HostDirectories.of(context).open(shared.toString())) {
            pinned.take(231000, NIGHT, java.time.Instant.EPOCH).made(id);
        }
        return shared;
    }

    private static String traceId(final @Nullable String trace) {
        return trace == null ? "none" : trace.split("-")[1];
    }

    private static int liftRestart(final PoreloContext context) {
        final var line = org.fuin.porelo.app.PoreloCli.commandLine(context);
        line.setOut(new java.io.PrintWriter(new java.io.StringWriter()));
        line.setErr(new java.io.PrintWriter(new java.io.StringWriter()));
        return line.execute("lift", "restart");
    }

    /** What the person's server adds for a task. */
    private static DaemonContracts registered(
            final PoreloContext context, final ReadingSweep sweep) {
        final DaemonContracts contracts = new DaemonContracts(DaemonContracts.Rules.NONE);
        TaskMethods.add(
                contracts,
                context,
                TaskInventory.deriving(context),
                new org.fuin.porelo.app.task.TaskControl(context),
                org.fuin.porelo.app.vault.AgentSignInRuns.of(context),
                sweep,
                ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()),
                Callers.PERSON,
                NoListings.NONE);
        return contracts;
    }

    /** Lifts a hold as the person, over the contract the server adds; returns what it sent. */
    private static List<Map<String, Object>> lift(
            final DaemonContracts contracts, final String kind, final String id)
            throws IOException {
        return ContractCalls.ask(
                contracts, "LiftStartsHold", Callers.PERSON, Map.of("kind", kind, "id", id), false);
    }

    private static RestartReturns.State state(final PoreloContext context) {
        return standing(context).state();
    }

    private static RestartReturns.Standing standing(final PoreloContext context) {
        return new RestartReturns(context)
                .standings(new TaskInventory(TaskInventory.Parts.of(context)).tasks())
                .get(NIGHT);
    }

    private static void register(
            final PoreloContext context, final ReadingSweep sweep, final boolean bringingBack) {
        TaskStartMethods.shared(
                context,
                org.fuin.porelo.app.vault.AgentSignInRuns.of(context),
                ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()),
                sweep,
                bringingBack ? Callers.PERSON : null);
    }

    private static void eventually(final Runnable check) throws InterruptedException {
        AssertionError last = null;
        for (int tries = 0; tries < 100; tries++) {
            try {
                check.run();
                return;
            } catch (AssertionError ex) {
                last = ex;
                Thread.sleep(100);
            }
        }
        throw last;
    }

    /** Waits for the pass the last nudge started to end. */
    private static void settled(final RestartPasses passes) throws InterruptedException {
        for (int tries = 0; tries < 100 && passes.passing(); tries++) {
            Thread.sleep(50);
        }
    }

    private static Path vaultFile(final PoreloContext context) throws IOException {
        final Path file = context.paths().vault().vaultFile();
        Files.createDirectories(file.getParent());
        return file;
    }

    private static RestartReturns.Outcome outcomeOf(
            final PoreloContext context, final RestartPasses.Start start) {
        return new RestartPasses(context, start).started(night(context));
    }

    private static TaskInventory.Task night(final PoreloContext context) {
        return new TaskInventory(TaskInventory.Parts.of(context))
                .tasks().stream()
                        .filter(task -> NIGHT.equals(task.name()))
                        .findFirst()
                        .orElseThrow();
    }

    /** An account after a restart of the host whose person has said Go on. */
    private PoreloContext lifted() throws IOException {
        return lifted(dir);
    }

    private PoreloContext lifted(final Path root) throws IOException {
        final PoreloContext context = context(root);
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        return context;
    }

    private PoreloContext context() throws IOException {
        return context(dir);
    }

    private static PoreloContext context(final Path root) throws IOException {
        return context(root, new FakeCommandRunner());
    }

    private static PoreloContext context(final Path root, final FakeCommandRunner runner)
            throws IOException {
        Files.createDirectories(root);
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> root.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> root.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> root.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> root.resolve("r").toString();
                                    default -> null;
                                },
                        root);
        runner.answering(
                "ps", NIGHT + "\tExited (137)\t\t\tp\tguarded\tr\t\t" + "1".repeat(12) + "\n");
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, root.resolve("bin")), args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        final Path saved = context.paths().tasks().taskRecord(NIGHT);
        Files.createDirectories(saved);
        Files.writeString(
                saved.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\": 1, \"mode\": \"unattended\","
                        + " \"startedAt\": \"2026-01-01T00:00:00Z\"}");
        final Path record = context.paths().tasks().workRecord(NIGHT);
        Files.createDirectories(record.getParent());
        Files.writeString(
                record,
                "{\"task\": \""
                        + NIGHT
                        + "\", \"project\": \"p\", \"startedAt\": \"2026-01-01T00:00:00Z\"}");
        final Path kept = context.paths().tasks().startsLetGo();
        Files.createDirectories(kept.getParent());
        Files.writeString(kept, "{\"boot\": \"" + OTHER_BOOT + "\", \"initStart\": 1}");
        return context;
    }
}
