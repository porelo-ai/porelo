package org.fuin.porelo.app.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.HostKinds;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.messaging.TransportLifecycle;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.app.model.UnhandedWork;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.task.TaskControlSeams;
import org.fuin.porelo.app.task.TaskPanic;
import org.fuin.porelo.app.task.TaskResumeCommand;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Guards against continuing shutdown while a task container survives. */
class TaskStopSurvivorsTest {
    private static final String CONTAINER = "porelo-uc-shell-1";
    private final StoppingCommandRunner runner = new StoppingCommandRunner();

    private PoreloContext context(Path dir) throws IOException {
        return context(dir, "a1b2c3d4e5f6");
    }

    private PoreloContext context(Path dir, String id) throws IOException {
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
        runner.answering("ps", CONTAINER + "\tUp 4 minutes\t\t\tuc\tguarded\t\t\t" + id + "\n");
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .recognizingTasks();
        Sidecar.recordId(context.paths().tasks().containerState(CONTAINER), id);
        LegacyTaskFixture.record(context, CONTAINER, "uc", id);
        Files.copy(
                context.paths().tasks().taskRecord(CONTAINER).resolve("sidecar.json"),
                context.paths().tasks().containerState(CONTAINER).resolve("sidecar.json"));
        new TaskState(context).save(CONTAINER);
        return context;
    }

    @Test
    void aRemovalWhereTheInstallationKindCannotBeReadGoesOnAndTellsNoHost(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        final Path program = Files.writeString(dir.resolve("porelo-host"), "");
        final Path configuration =
                HostKinds.record(dir.resolve("host-config"), "server").getParent();
        final TaskControl control = new TaskControl(context);
        TaskControlSeams.hosts(
                control,
                machine -> new HostPerson(machine, program, configuration, HostKinds.AS_ROOTS));

        final java.io.ByteArrayOutputStream printed = new java.io.ByteArrayOutputStream();
        final java.io.PrintStream original = System.err;
        System.setErr(
                new java.io.PrintStream(printed, true, java.nio.charset.StandardCharsets.UTF_8));
        final TaskControl.Stopped result;
        try {
            result = control.remove(CONTAINER, false, true);
        } finally {
            System.setErr(original);
        }

        assertThat(result.removed()).as("the task is removed").isTrue();
        assertThat(runner.lines())
                .as("no host is told while whether this is one cannot be read")
                .noneMatch(line -> line.contains(program + " task end"));
        assertThat(printed.toString(java.nio.charset.StandardCharsets.UTF_8))
                .as("the removal says what it leaves behind")
                .contains("porelo: no host was told that task ")
                .contains("installation server is neither local nor host")
                .contains("the host keeps the task's record")
                .contains(
                        "the next start of that name is refused until the installation kind can"
                                + " be read and the task is removed again");
    }

    @Test
    void aRemovalEndsTheHostsRecordWithoutTheVault(@TempDir Path dir) throws IOException {
        // A record left on the host refuses the next start of the same name with exit 65; a
        // removal with no unlocked vault cannot read the task's key, and must tell the host anyway.
        final PoreloContext context = context(dir);
        final Path program = Files.writeString(dir.resolve("porelo-host"), "");
        runner.answering("task end", "{\"task\":\"shell-1\",\"ended\":true}\n");
        final TaskControl control = new TaskControl(context);
        TaskControlSeams.hosts(
                control,
                machine ->
                        new HostPerson(
                                machine,
                                program,
                                recordedHost(dir.resolve("host-config")),
                                HostKinds.AS_ROOTS));

        final TaskControl.Stopped result = control.remove(CONTAINER, false, true);

        assertThat(result.removed()).as("the task is removed").isTrue();
        assertThat(runner.lines())
                .as("the host is told the task ended, by its project and its name")
                .anyMatch(line -> line.contains(program + " task end uc shell-1"));
    }

    @ParameterizedTest
    @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void aStopIsCleanOnlyWhenTheRuntimeConfirmsIt(boolean purge, boolean fails, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        if (fails) {
            runner.failing("podman stop", 125, "runtime refused");
            if (purge) runner.failing("podman rm", 125, "runtime refused");
        }
        final TaskControl control = new TaskControl(context);
        final TaskControl.Stopped result =
                purge ? control.remove(CONTAINER, false, true) : control.stop(CONTAINER);
        assertSoftly(
                softly -> {
                    softly.assertThat(result.clean())
                            .as("a surviving container prevents a clean stop")
                            .isEqualTo(!fails);
                    softly.assertThat(result.removed())
                            .as("only a confirmed purge removes records")
                            .isEqualTo(purge && !fails);
                    softly.assertThat(
                                    Files.isDirectory(
                                            context.paths().tasks().containerState(CONTAINER)))
                            .as("runtime identity survives a failed purge")
                            .isEqualTo(!purge || fails);
                    softly.assertThat(
                                    Files.isRegularFile(
                                            context.paths()
                                                    .tasks()
                                                    .taskRecord(CONTAINER)
                                                    .resolve(Sidecar.RECORDED_ID)))
                            .as("durable identity is checked independently")
                            .isEqualTo(!purge || fails);
                    softly.assertThat(context.recordedId(CONTAINER))
                            .as("durable identity survives a failed purge")
                            .isEqualTo(purge && !fails ? null : "a1b2c3d4e5f6");
                    if (fails) {
                        softly.assertThat(result.surviving())
                                .as("the survivor identifies the container")
                                .anyMatch(value -> value.contains("container " + CONTAINER));
                    } else {
                        softly.assertThat(result.surviving())
                                .as("a confirmed stop has no survivors")
                                .isEmpty();
                    }
                });
    }

    @ParameterizedTest
    @CsvSource({"stop,false", "stop,true", "all,false", "all,true", "panic,false", "panic,true"})
    void shutdownCommandsFailAndNameAContainerThatSurvives(
            String verb, boolean fails, @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        if (fails) {
            runner.failing("podman stop", 125, "runtime refused");
        }
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final picocli.CommandLine cli =
                PoreloCli.commandLine(context)
                        .setOut(new PrintWriter(out))
                        .setErr(new PrintWriter(err));
        final String[] arguments =
                switch (verb) {
                    case "stop" -> new String[] {"task", "stop", CONTAINER};
                    case "all" -> new String[] {"task", "stop", "--all"};
                    default -> new String[] {"panic"};
                };
        final int exit = cli.execute(arguments);
        assertSoftly(
                softly -> {
                    softly.assertThat(exit)
                            .as("shutdown must fail while its container runs")
                            .isEqualTo(fails ? 70 : 0);
                    if (fails) {
                        softly.assertThat(err.toString())
                                .as("stderr names the surviving container")
                                .contains("container " + CONTAINER);
                    } else {
                        softly.assertThat(err.toString())
                                .as("a confirmed shutdown has no error")
                                .isEmpty();
                    }
                    softly.assertThat(out.toString())
                            .as("a container survivor is not a negative helper count")
                            .doesNotContain("helpers   -1");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"running", "stopping", "paused", "restarting", "unknown", "error"})
    void anUnconfirmedStopByIdFailsAndNamesTheSurvivor(String state, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        runner.failing("podman stop", 125, "runtime refused");
        // Even a rename that hides the inventory row cannot hide the recorded container.
        runner.answering("ps", "renamed\tUp 4 minutes\t\t\tuc\tguarded\t\t\ta1b2c3d4e5f6\n");
        if (state.equals("error"))
            runner.failing("{{.State.Status}} a1b2c3d4e5f6", 125, "inspect failed");
        else runner.answering("{{.State.Status}} a1b2c3d4e5f6", state);
        final TaskControl.Stopped result = new TaskControl(context).stop(CONTAINER);
        assertThat(runner.lines())
                .as("inspection targets the captured recorded identity")
                .contains("podman container inspect --format {{.State.Status}} a1b2c3d4e5f6");
        assertThat(result.clean()).as("only a positively terminal state is clean").isFalse();
        assertThat(result.surviving())
                .as("the recorded container is named despite its rename")
                .anyMatch(value -> value.contains(CONTAINER));
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final int exit =
                PoreloCli.commandLine(context)
                        .setOut(new PrintWriter(out))
                        .setErr(new PrintWriter(err))
                        .execute("task", "stop", CONTAINER);
        assertThat(exit).as("unconfirmed stop fails").isEqualTo(70);
        assertThat(err.toString())
                .as("stderr names the survivor")
                .contains("porelo: still running: container " + CONTAINER);
        assertThat(out.toString())
                .as("stdout keeps helper counts separate")
                .contains("helpers   0 of 0 stopped")
                .doesNotContain("still running");
    }

    @ParameterizedTest
    @CsvSource({
        "stopping,false",
        "paused,false",
        "renamed,false",
        "error,false",
        "stopping,true",
        "paused,true",
        "renamed,true",
        "error,true"
    })
    void panicSelectsEveryUnconfirmedRecordedIdentity(
            String state, boolean fails, @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        final String name = state.equals("renamed") ? "renamed" : CONTAINER;
        runner.answering(
                "ps",
                name
                        + "\t"
                        + (state.equals("renamed") ? "Up 4 minutes" : state)
                        + "\t\t\tuc\tguarded\t\t\ta1b2c3d4e5f6\n");
        runner.initially(state.equals("renamed") ? "running" : state);
        if (state.equals("error")) {
            runner.failing("{{.State.Status}} a1b2c3d4e5f6", 125, "inspect failed");
        } else if (fails) {
            runner.answering(
                    "{{.State.Status}} a1b2c3d4e5f6", state.equals("renamed") ? "running" : state);
        }
        if (fails) runner.failing("podman stop", 125, "runtime refused");
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final int exit =
                PoreloCli.commandLine(context)
                        .setOut(new PrintWriter(out))
                        .setErr(new PrintWriter(err))
                        .execute("panic");
        assertThat(runner.lines())
                .as("panic selects the recorded id regardless of inventory state or name")
                .contains("podman stop --time 5 a1b2c3d4e5f6");
        assertThat(exit)
                .as("only confirmed stops succeed")
                .isEqualTo(fails || state.equals("error") ? 70 : 0);
        assertThat(out.toString())
                .as("unconfirmed identities cannot mean nothing is running")
                .doesNotContain("nothing is running");
        if (fails || state.equals("error")) {
            assertThat(err.toString()).as("unconfirmed identity is named").contains(CONTAINER);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"panic", "stop", "remove"})
    void aTaskWhoseRecordAnOlderPoreloWroteIsStoppedByItsRecordedId(String how, @TempDir Path dir)
            throws IOException {
        // After an upgrade a task started by an older Porelo, its record lacking a field now
        // required, could be neither stopped nor removed, and a panic died and stopped nothing.
        final PoreloContext context = context(dir);
        for (final Path state :
                List.of(
                        context.paths().tasks().taskRecord(CONTAINER),
                        context.paths().tasks().containerState(CONTAINER))) {
            final Path sidecar = state.resolve("sidecar.json");
            if (Files.exists(sidecar)) {
                final java.util.Map<?, ?> fields =
                        (java.util.Map<?, ?>)
                                java.util.Objects.requireNonNull(
                                        org.fuin.porelo.contracts.base.Json.parse(
                                                Files.readString(sidecar)));
                final java.util.Map<Object, Object> older = new java.util.LinkedHashMap<>(fields);
                older.remove("limits");
                Files.writeString(sidecar, org.fuin.porelo.contracts.base.Json.write(older));
            }
        }
        runner.initially("running");
        final StringWriter err = new StringWriter();
        PoreloCli.commandLine(context)
                .setOut(new PrintWriter(new StringWriter()))
                .setErr(new PrintWriter(err))
                .execute(
                        switch (how) {
                            case "panic" -> new String[] {"panic"};
                            case "stop" -> new String[] {"task", "stop", CONTAINER};
                            default ->
                                    new String[] {
                                        "task", "remove", "--force", "--no-input", CONTAINER
                                    };
                        });

        assertThat(runner.lines())
                .as("the container is stopped by the id Porelo recorded beside its record: %s", err)
                .contains("podman stop --time 5 a1b2c3d4e5f6");
        assertThat(err.toString()).as("nothing dies on the record").doesNotContain("Exception");
    }

    @ParameterizedTest
    @ValueSource(strings = {"panic", "stop"})
    void aStoppedTaskNoLongerWaitsForItsChat(String how, @TempDir Path dir) throws IOException {
        // Harm: its log says Porelo keeps trying to take it in, which nothing does any more.
        final PoreloContext context = context(dir);
        final var mailbox =
                new org.fuin.porelo.app.mailbox.Mailbox(
                        context.paths().messaging().mailbox(CONTAINER));
        mailbox.create();
        final Path waits = mailbox.record().resolve("conversation-outside");
        Files.writeString(waits, "too many sign-ins");
        runner.initially("running");

        PoreloCli.commandLine(context)
                .setOut(new PrintWriter(new StringWriter()))
                .setErr(new PrintWriter(new StringWriter()))
                .execute(
                        how.equals("panic")
                                ? new String[] {"panic"}
                                : new String[] {"task", "stop", CONTAINER});

        assertThat(waits).doesNotExist();
    }

    @Test
    void aNameThatIsNoContainerNameNeverReachesAnotherTasksRecordedId(@TempDir Path dir)
            throws IOException {
        // A path through another folder would read the recorded id of the task it ends in, and
        // stop that task under a name its own records were never asked about.
        final PoreloContext context = context(dir);
        Files.createDirectories(context.paths().tasks().containerState("porelo-uc-other"));
        final String given = "porelo-uc-other/../" + CONTAINER;
        final TaskTarget.Found refused =
                new TaskTarget.Found(
                        null, "unreadable", TaskTarget.NONE, TaskIdentities.Reason.INVALID_RECORD);

        assertThat(TaskTarget.stoppable(context, given, refused))
                .as("only a container's own name is taken by its recorded id")
                .isSameAs(refused);
        assertThat(TaskTarget.stoppable(context, CONTAINER, refused).container())
                .as("the container's own name is")
                .isEqualTo(CONTAINER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"exited", "created", "absent"})
    void panicSkipsOnlyConfirmedTerminalOrAbsentIdentities(String state, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        runner.answering("ps", state.equals("absent") ? "" : "a1b2c3d4e5f6\t" + state + "\n");
        final StringWriter out = new StringWriter();
        final int exit =
                PoreloCli.commandLine(context).setOut(new PrintWriter(out)).execute("panic");
        assertThat(exit).as("confirmed inactive tasks need no stop").isZero();
        assertThat(out.toString())
                .as("absence is claimed only after direct confirmation")
                .contains("nothing is running");
        assertThat(runner.lines())
                .filteredOn(line -> !line.startsWith("logger "))
                .as(
                        "selection uses one bulk identity inventory; the hold's event is anchored apart")
                .containsExactly("podman ps --all --no-trunc --format {{.ID}}\t{{.State}}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"exited", "stopped", "created"})
    void aTerminalStateConfirmsAStop(String state, @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        runner.answering("{{.State.Status}} a1b2c3d4e5f6", state);
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final int exit =
                PoreloCli.commandLine(context)
                        .setOut(new PrintWriter(out))
                        .setErr(new PrintWriter(err))
                        .execute("task", "stop", CONTAINER);
        assertThat(exit).as("confirmed terminal state succeeds").isZero();
        assertThat(out.toString())
                .as("helper census is exact")
                .contains("helpers   0 of 0 stopped")
                .doesNotContain("still running");
        assertThat(err.toString())
                .as("a confirmed stop has no survivors")
                .doesNotContain("still running");
    }

    @ParameterizedTest
    @ValueSource(strings = {"running", "stopping", "paused", "exited", "error"})
    void aFailedPurgeKeepsRecordsAndDoesNotClaimRemoval(String state, @TempDir Path dir)
            throws IOException {
        final PoreloContext context =
                context(dir).asking(prompt -> "fixture-passphrase".toCharArray());
        project(dir);
        Files.writeString(
                dir.resolve("project.yml"),
                "project:\n  name: uc\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\nmail:\n  transports:\n    room: {}\n  peers:\n    reviewer: { address: 'room:', trust: vouched }\n");
        assertThat(GateSupport.byName(context, "uc").mail().conversations())
                .as("the fixture project declares the task's conversation")
                .contains("room");
        final Path adapters =
                TransportDirectory.of(context.paths().messaging()).locations().getFirst();
        Files.createDirectories(adapters);
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"lifecycle\":[\"retire\"]}");
        runner.answering(" retire ", "{}");
        Files.createDirectories(context.vault().path().getParent());
        context.vault()
                .write(
                        java.util.Map.of(
                                VaultNames.TASK_PREFIX + CONTAINER + "/route/service",
                                        org.fuin.porelo.vault.VaultEntry.of("fixture-route"),
                                VaultNames.TRANSPORT_PREFIX + "room/task/" + CONTAINER,
                                        org.fuin.porelo.vault.VaultEntry.of(
                                                "{\"TASK\":\"fixture-account\"}")),
                        "fixture-passphrase".toCharArray());
        context.openerAsking(false, new PrintWriter(new StringWriter()));
        final TaskGuide guide = new TaskGuide(context.paths(), CONTAINER);
        Files.createDirectories(guide.directory());
        Files.writeString(guide.file(), "guide to keep");
        runner.failing("podman stop", 125, "runtime refused");
        runner.failing("podman rm", 125, "runtime refused");
        if (state.equals("error"))
            runner.failing("{{.State.Status}} a1b2c3d4e5f6", 125, "inspect failed");
        else runner.answering("{{.State.Status}} a1b2c3d4e5f6", state);
        new TaskSession(context).record(CONTAINER, "session-to-keep");
        final Path mailbox = context.paths().messaging().mailbox(CONTAINER);
        Files.createDirectories(mailbox);
        Files.writeString(mailbox.resolve("sentinel"), "message to keep");
        final Path journal = context.paths().tasks().clearanceJournal(CONTAINER);
        Files.createDirectories(journal.getParent());
        Files.writeString(journal, "decision to keep");
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final int exit =
                PoreloCli.commandLine(context)
                        .setOut(new PrintWriter(out))
                        .setErr(new PrintWriter(err))
                        .execute("task", "remove", CONTAINER, "--force");
        assertThat(exit).as("failed removal fails the command").isEqualTo(70);
        assertThat(err.toString())
                .as("stderr names the surviving container")
                .contains("porelo: still running: container " + CONTAINER);
        assertThat(out.toString())
                .as("a failed purge is never reported removed")
                .doesNotContain("removed");
        assertThat(Files.isDirectory(context.paths().tasks().containerState(CONTAINER)))
                .as("state is kept for retry")
                .isTrue();
        assertThat(context.paths().tasks().taskRecord(CONTAINER).resolve(Sidecar.RECORDED_ID))
                .as("durable record survives independently of the runtime record")
                .hasContent("a1b2c3d4e5f6\n");
        assertThat(new TaskSession(context).recorded(CONTAINER))
                .as("session survives the failed purge")
                .contains("session-to-keep");
        assertThat(mailbox.resolve("sentinel"))
                .as("mailbox survives the failed purge")
                .hasContent("message to keep");
        assertThat(journal)
                .as("journal is not closed before confirmed removal")
                .hasContent("decision to keep");
        assertThat(guide.file())
                .as("the surviving task keeps its guide")
                .hasContent("guide to keep");
        assertThat(new TaskSecrets(context).read(CONTAINER).orElseThrow().routes())
                .as("route credentials survive for retry")
                .containsKey("service");
        assertThat(
                        new TransportLifecycle(
                                        context, TransportDirectory.of(context.paths().messaging()))
                                .secrets("room", "task/" + CONTAINER))
                .as("conversation credentials survive for retry")
                .containsKey("TASK");
        assertThat(runner.lines())
                .as("a surviving task is never retired from its conversation")
                .noneMatch(line -> line.contains(" retire "));
        assertThat(context.recordedId(CONTAINER))
                .as("durable identity is kept for retry")
                .isEqualTo("a1b2c3d4e5f6");
    }

    @ParameterizedTest
    @ValueSource(strings = {"running", "paused", "stopping", "restarting"})
    void removalRefusesAnActiveRecordedIdentityDespiteARename(String state, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        runner.answering("ps", "renamed\tPaused\t\t\tuc\tguarded\t\t\ta1b2c3d4e5f6\n");
        runner.initially(state);
        runner.answering("git status --porcelain", "0 0");
        new TaskControl(context).remove(CONTAINER, false, false);
        assertThat(runner.lines())
                .as("unforced removal cannot destroy an active recorded container")
                .noneMatch(line -> line.startsWith("podman rm "));
    }

    @ParameterizedTest
    @ValueSource(strings = {"running", "paused", "stopping", "restarting"})
    void stoppingARenamedActiveIdentitySavesItsFreshCensus(String state, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        runner.answering("ps", "renamed\tPaused\t\t\tuc\tguarded\t\t\ta1b2c3d4e5f6\n");
        runner.initially(state);
        runner.answering("git status --porcelain", "2 3");
        new TaskControl(context).stop(CONTAINER);
        assertThat(UnhandedWork.read(context.paths().tasks().containerState(CONTAINER)))
                .as("the census is taken from the recorded identity before stopping")
                .extracting(
                        UnhandedWork.Held::readable,
                        UnhandedWork.Held::changedFiles,
                        UnhandedWork.Held::unpushedCommits)
                .containsExactly(true, 2, 3);
        assertThat(UnhandedWork.read(context.paths().tasks().taskRecord(CONTAINER)).changedFiles())
                .as("the measured work survives a reboot")
                .isEqualTo(2);
    }

    @Test
    void removalRefusesAnUnmeasuredStoppedIdentityDespiteARename(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        runner.answering("ps", "");
        runner.initially("exited");
        runner.afterStop("exited");
        assertThat(new TaskControl(context).remove(CONTAINER, false, false).outcome())
                .as("an existing identity needs a census even without an inventory name")
                .isEqualTo(TaskControl.Outcome.NOTHING_KNOWS);
        assertThat(runner.lines())
                .as("unknown work cannot be discarded")
                .noneMatch(line -> line.startsWith("podman rm "));
    }

    @ParameterizedTest
    @ValueSource(strings = {"running", "exited"})
    void aFailedStopInvalidatesBothWorkNotesWithoutSavingLiveState(
            String initial, @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        runner.initially(initial);
        runner.afterStop("running");
        runner.answering("git status --porcelain", "0 0");
        final Path runtime = context.paths().tasks().containerState(CONTAINER);
        final Path durable = context.paths().tasks().taskRecord(CONTAINER);
        UnhandedWork.note(runtime, new UnhandedWork.Held(true, 0, 0, null));
        new TaskState(context).save(CONTAINER);
        Files.writeString(runtime.resolve("task.json"), "live state must not be saved");
        runner.failing("podman stop", 125, "refused");
        new TaskControl(context).stop(CONTAINER);
        assertThat(runtime.resolve(UnhandedWork.FILE))
                .as("a failed stop invalidates the runtime census")
                .doesNotExist();
        assertThat(durable.resolve(UnhandedWork.FILE))
                .as("a reboot cannot restore an old clean census")
                .doesNotExist();
        assertThat(durable.resolve("task.json"))
                .as("live state is not saved as stopped")
                .doesNotExist();
        runner.initially("exited");
        runner.afterStop("exited");
        assertThat(new TaskControl(context).remove(CONTAINER, false, false).outcome())
                .as("later removal must refuse the unknown work")
                .isEqualTo(TaskControl.Outcome.NOTHING_KNOWS);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void recoveryDoesNotClaimOrAcceptAnUnconfirmedRemoval(boolean fails, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        if (fails) runner.failing("podman rm", 125, "refused");
        final StringWriter output = new StringWriter();
        final boolean recovered =
                TaskResumeCommand.recover(
                        CONTAINER,
                        new Offer(
                                question -> "y", false, false, new PrintWriter(new StringWriter())),
                        context,
                        dir,
                        new PrintWriter(output));
        assertThat(recovered).as("only confirmed removal completes recovery").isEqualTo(!fails);
        if (fails) {
            assertThat(output.toString())
                    .as("recovery names the survivor without claiming removal")
                    .contains("container " + CONTAINER)
                    .doesNotContain("removed   ");
        } else {
            assertThat(output.toString())
                    .as("confirmed removal can be reported")
                    .contains("removed   " + CONTAINER);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aFailedInventoryFailsPanicEvenForAPreview(boolean preview, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        runner.failing("ps", 125, "inventory unavailable");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new TaskPanic(context).panic(preview))
                .as("an unreadable inventory cannot imply that historical tasks run")
                .isInstanceOf(org.fuin.porelo.core.process.CommandException.class);
        assertThat(runner.lines())
                .as("failed selection never stops anything")
                .noneMatch(line -> line.startsWith("podman stop "));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void panicUsesOneInventoryAndPreservesItsOrder(boolean preview, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        final String other = "porelo-uc-z-last";
        Sidecar.recordId(context.paths().tasks().containerState(other), "bbbbbbbbbbbb");
        LegacyTaskFixture.record(context, other, "uc", "bbbbbbbbbbbb");
        Files.copy(
                context.paths().tasks().taskRecord(other).resolve("sidecar.json"),
                context.paths().tasks().containerState(other).resolve("sidecar.json"));
        runner.answering("ps", "bbbbbbbbbbbb\tpaused\na1b2c3d4e5f6\tstopping\nforeign\trunning\n");
        assertThat(new TaskPanic(context).panic(preview).tasks())
                .as("only recorded identities, in runtime order")
                .extracting(TaskPanic.Stopped::name)
                .containsExactly(other, CONTAINER);
        assertThat(runner.lines().stream().filter(line -> line.startsWith("podman ps ")))
                .as("selection makes one bulk query")
                .containsExactly("podman ps --all --no-trunc --format {{.ID}}\t{{.State}}");
        assertThat(runner.lines().stream().filter(line -> line.contains("{{.State.Status}}")))
                .as("inspection is only the verification after each stop")
                .hasSize(preview ? 0 : 2);
        if (!preview)
            assertThat(runner.lines().indexOf("podman stop --time 5 bbbbbbbbbbbb"))
                    .as("there is no pre-stop inspection")
                    .isLessThan(
                            runner.lines()
                                    .indexOf(
                                            "podman container inspect --format {{.State.Status}} bbbbbbbbbbbb"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"paused", "stopping", "running"})
    void vaultClearingKeepsALockedVaultForARenamedActiveIdentity(String state, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        runner.answering("ps", "a1b2c3d4e5f6\t" + state + "\n");
        Files.createDirectories(context.vault().path().getParent());
        context.vault()
                .write(
                        java.util.Map.of(
                                VaultNames.TASK_PREFIX + CONTAINER + "/route/service",
                                org.fuin.porelo.vault.VaultEntry.of("fixture-token")),
                        "fixture-passphrase".toCharArray());
        new VaultClearing(context).clear(false, true);
        assertThat(context.vault().path())
                .as("force cannot clear past a recorded active task holding a token")
                .exists();
    }

    private void project(Path dir) throws IOException {
        final Path file = dir.resolve("project.yml");
        Files.writeString(file, "project:\n  name: uc\n  security_class: guarded\n");
        final Path registry = dir.resolve("data/porelo/projects");
        Files.createDirectories(registry);
        Files.writeString(registry.resolve("uc"), file + "\n");
        Files.createDirectories(dir.resolve("data/porelo/mirrors/uc.git/objects"));
    }

    @Test
    void projectDeletionReportsAFailedPurgeAndKeepsTheMirror(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        project(dir);
        runner.failing("podman stop", 125, "runtime refused");
        runner.failing("podman rm", 125, "runtime refused");
        final ProjectDeletion.Result result =
                new ProjectDeletion(context).delete("uc", false, true);
        assertThat(result.outcome())
                .as("failed task purge prevents project deletion")
                .isEqualTo(ProjectDeletion.Outcome.FAILED);
        assertThat(result.detail())
                .as("project deletion names the failed task")
                .contains(CONTAINER);
        assertThat(dir.resolve("data/porelo/mirrors/uc.git"))
                .as("work at the gate is kept")
                .isDirectory();
    }

    @Test
    void clearingReportsAFailedPurge(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        project(dir);
        runner.failing("podman stop", 125, "runtime refused");
        runner.failing("podman rm", 125, "runtime refused");
        final Clearing.Result result = new Clearing(context).project("uc", false, true);
        assertThat(result.items())
                .as("clearing reports the failed removal")
                .anyMatch(item -> item.status() == Clearing.Status.NOT_REMOVED);
        assertThat(context.recordedId(CONTAINER))
                .as("clearing keeps the identity for retry")
                .isEqualTo("a1b2c3d4e5f6");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void accountClearingKeepsTransportsAfterAFailedPurge(boolean builtIn, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        if (builtIn) {
            new TaskState(context).forget(CONTAINER);
            try (var paths = Files.walk(context.paths().tasks().containerState(CONTAINER))) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList())
                    Files.delete(path);
            }
            final String actual = "porelo-default-shell-1";
            TaskIdentityFixture.record(
                    context.paths(), actual, "default", "shell-1", "a1b2c3d4e5f6");
            Sidecar.recordId(context.paths().tasks().containerState(actual), "a1b2c3d4e5f6");
            Files.copy(
                    context.paths().tasks().taskRecord(actual).resolve("sidecar.json"),
                    context.paths().tasks().containerState(actual).resolve("sidecar.json"));
            runner.answering(
                    "ps", actual + "\tUp 4 minutes\t\t\tdefault\tguarded\t\t\ta1b2c3d4e5f6\n");
        } else {
            project(dir);
        }
        runner.failing("podman stop", 125, "runtime refused");
        runner.failing("podman rm", 125, "runtime refused");
        final Path files =
                context.paths().xdg().state().resolve("transport/room/conversation.json");
        Files.createDirectories(files.getParent());
        Files.writeString(files, "conversation to keep");
        final StringWriter out = new StringWriter();
        final int exit =
                PoreloCli.commandLine(context)
                        .setOut(new PrintWriter(out))
                        .setErr(new PrintWriter(new StringWriter()))
                        .execute("clear", "--yes", "--force");
        assertThat(files)
                .as("a surviving task keeps its transport's local files")
                .hasContent("conversation to keep");
        assertThat(exit).as("failed account clearing fails the command").isNotZero();
        assertThat(out.toString())
                .as("the skipped cleanup explains why")
                .contains("transport")
                .contains("removal failed");
    }

    @ParameterizedTest
    @ValueSource(strings = {"task remove", "project remove"})
    void anInteractiveStopNamesSurvivorsAndFails(String verb, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        project(dir);
        runner.answering("git status --porcelain", "0 0");
        runner.failing("podman stop", 125, "runtime refused");
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final picocli.CommandLine cli;
        final String[] args;
        if (verb.equals("project remove")) {
            final ProjectRemoveCommand command = new ProjectRemoveCommand();
            command.setContext(context);
            command.asker = question -> "y";
            cli = new picocli.CommandLine(command);
            args = new String[] {"uc"};
        } else {
            cli = PoreloCli.commandLine(context);
            args = new String[] {"task", "remove", CONTAINER, "--yes"};
        }
        final int exit =
                cli.setOut(new PrintWriter(out)).setErr(new PrintWriter(err)).execute(args);
        assertThat(err.toString())
                .as("every interactive caller names the survivor")
                .contains("porelo: still running: container " + CONTAINER);
        assertThat(exit).as("a failed interactive stop fails its caller").isEqualTo(70);
        assertThat(out.toString())
                .as("a failed interactive stop cannot claim removal")
                .doesNotContain("removed   ");
    }

    private final List<ProcessHandle> started = new java.util.ArrayList<>();

    @AfterEach
    void endWhatWasStarted() {
        for (final ProcessHandle process : started) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
    }

    /**
     * Starts a helper that ignores SIGTERM, as does the child it starts, and records it in the
     * task's state directory.
     */
    private ProcessHandle stubbornHelper(PoreloContext context) throws IOException {
        final Process helper =
                new ProcessBuilder(
                                "sh",
                                "-c",
                                "trap '' TERM; (while :; do sleep 1; done) & echo ready;"
                                        + " while :; do sleep 1; done")
                        .redirectErrorStream(true)
                        .start();
        started.add(helper.toHandle());
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(helper.getInputStream()))) {
            assertThat(reader.readLine()).as("the helper traps SIGTERM").isEqualTo("ready");
        }
        record(context, helper.toHandle());
        return helper.toHandle();
    }

    private void record(PoreloContext context, ProcessHandle helper) throws IOException {
        final Path state = context.paths().tasks().containerState(CONTAINER);
        Files.createDirectories(state);
        HelperPid.record(state.resolve("watch.pid"), helper);
    }

    @Test
    void aForcedRemovalKillsAHelperAndItsChildThatOutliveTheirStop(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        final ProcessHandle helper = stubbornHelper(context);
        final List<ProcessHandle> children = helper.descendants().toList();
        started.addAll(children);
        assertThat(children).as("the helper started a child").isNotEmpty();

        final TaskControl.Stopped result = new TaskControl(context).remove(CONTAINER, false, true);

        assertThat(result.surviving()).as("nothing outlives SIGKILL").isEmpty();
        assertThat(helper.isAlive()).as("the helper is killed").isFalse();
        assertThat(children)
                .as("the helper's child is killed, though it is no longer its descendant")
                .noneMatch(TaskStopSurvivorsTest::running);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aStopTheRuntimeCannotConfirmKeepsTheHelpersAndTheirPidFiles(
            boolean purge, @TempDir Path dir) throws IOException {
        // Harm: helpers stopped and their pid files forgotten while the container may still run:
        // it runs without them, and no later stop finds them.
        final PoreloContext context = context(dir);
        final Process helper = new ProcessBuilder("sleep", "600").start();
        started.add(helper.toHandle());
        record(context, helper.toHandle());
        runner.failing("podman stop", 125, "runtime refused");
        runner.failing("podman rm", 125, "runtime refused");
        runner.failing("{{.State.Status}} a1b2c3d4e5f6", 125, "runtime socket is offline");

        final TaskControl.Stopped result =
                purge
                        ? new TaskControl(context).remove(CONTAINER, false, true)
                        : new TaskControl(context).stop(CONTAINER);

        assertThat(result.clean()).isFalse();
        assertThat(helper.isAlive()).as("the helper of a task that may still run").isTrue();
        assertThat(context.paths().tasks().containerState(CONTAINER).resolve("watch.pid"))
                .as("the pid file a later stop finds it by")
                .exists();
    }

    @Test
    void aStopWithoutForceStillNamesAHelperThatIgnoresSigterm(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        final ProcessHandle helper = stubbornHelper(context);

        final TaskControl.Stopped result = new TaskControl(context).stop(CONTAINER);

        assertThat(result.surviving())
                .as("a stop without force sends no SIGKILL and names the survivor")
                .anyMatch(value -> value.startsWith(helper.pid() + " "));
        assertThat(helper.isAlive()).as("the helper was not killed").isTrue();
    }

    @Test
    void aStopWaitsForTheHelperThatStillRemovesWhatABuildStarted(@TempDir Path dir)
            throws IOException {
        // Harm: a stop that cleaned everything up ends as a failed one and names a process that
        // is gone a moment later.
        final PoreloContext context = context(dir);
        containersHelper(context, "for i in $(seq 60); do sleep 0.1; done; exit 0");

        final TaskControl.Stopped result = new TaskControl(context).stop(CONTAINER);

        assertThat(result.surviving())
                .as("a helper that ends once its removal is done is no survivor")
                .isEmpty();
        assertThat(result.clean()).as("the stop succeeded").isTrue();
    }

    @Test
    void aStopCleansUpItselfBeforeItWaitsForTheHelper(@TempDir Path dir) throws IOException {
        // Harm: a helper that hangs keeps a stop from removing what builds started.
        final PoreloContext made = context(dir, "ab".repeat(32));
        final Path cleaned = dir.resolve("cleaned");
        final PoreloContext context =
                new PoreloContext(
                                command -> {
                                    if (!command.arguments().contains("--format=json")) {
                                        return runner.run(command);
                                    }
                                    try {
                                        Files.writeString(cleaned, "");
                                    } catch (IOException ex) {
                                        throw new java.io.UncheckedIOException(ex);
                                    }
                                    return new org.fuin.porelo.core.process.CommandResult(
                                            command, 0, "[]", "");
                                },
                                made.paths(),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .recognizingTasks();
        final Path state = context.paths().tasks().containerState(CONTAINER);
        Files.setPosixFilePermissions(
                state, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        Files.writeString(state.resolve("containers.json"), "{}");
        final ProcessHandle helper =
                containersHelper(
                        context, "while [ ! -e '" + cleaned + "' ]; do sleep 0.1; done; exit 0");

        final TaskControl.Stopped result = new TaskControl(context).stop(CONTAINER);

        assertThat(result.surviving())
                .as("the helper, which ends only once the stop has cleaned up")
                .isEmpty();
        assertThat(helper.isAlive()).isFalse();
    }

    @Test
    void aHelperThatStillRemovesAfterTheWaitIsNamed(@TempDir Path dir) throws IOException {
        // Harm: a helper that hangs for good is never told of.
        final PoreloContext context =
                context(dir)
                        .withLimits(
                                new org.fuin.porelo.wire.LimitFactors(
                                        java.math.BigDecimal.ONE,
                                        new java.math.BigDecimal("0.1"),
                                        java.math.BigDecimal.ONE,
                                        java.math.BigDecimal.ONE));
        final ProcessHandle helper = containersHelper(context, ":");

        final TaskControl.Stopped result = new TaskControl(context).stop(CONTAINER);

        assertThat(result.clean()).isFalse();
        assertThat(result.surviving()).anyMatch(value -> value.startsWith(helper.pid() + " "));
    }

    /** Starts what stands for the helper of a build's containers; SIGTERM has it do as given. */
    private ProcessHandle containersHelper(PoreloContext context, String atTheSignal)
            throws IOException {
        final Process helper =
                new ProcessBuilder(
                                "sh",
                                "-c",
                                "trap '"
                                        + atTheSignal.replace("'", "\"")
                                        + "' TERM; echo ready; exec > /dev/null 2>&1;"
                                        + " while :; do sleep 0.1; done")
                        .redirectErrorStream(true)
                        .start();
        started.add(helper.toHandle());
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(helper.getInputStream()))) {
            assertThat(reader.readLine()).as("the helper traps SIGTERM").isEqualTo("ready");
        }
        HelperPid.record(
                context.paths().tasks().containerState(CONTAINER).resolve("containers.pid"),
                helper.toHandle());
        return helper.toHandle();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aHelperThatOnlyWaitsToBeReapedCountsAsStopped(boolean purge, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        // The parent execs into a sleep that never reaps its child: the stopped helper stays a
        // zombie.
        final Process parent =
                new ProcessBuilder("sh", "-c", "sleep 30 & echo $!; exec sleep 60")
                        .redirectErrorStream(true)
                        .start();
        started.add(parent.toHandle());
        final long pid;
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(parent.getInputStream()))) {
            pid = Long.parseLong(reader.readLine().strip());
        }
        final ProcessHandle helper = ProcessHandle.of(pid).orElseThrow();
        // Stopped only after the parent became the sleep, which never reaps: the shell before it
        // might.
        final long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (!parent.toHandle().info().command().orElse("").endsWith("sleep")
                && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertThat(parent.toHandle().info().command())
                .as("the parent became the sleep")
                .hasValueSatisfying(command -> assertThat(command).endsWith("sleep"));
        record(context, helper);

        final TaskControl control = new TaskControl(context);
        final TaskControl.Stopped result =
                purge ? control.remove(CONTAINER, false, true) : control.stop(CONTAINER);

        assertThat(state(pid)).as("the stopped helper is a zombie").isEqualTo("Z");
        assertThat(result.surviving()).as("a zombie is not reported as running").isEmpty();
    }

    private static boolean running(ProcessHandle process) {
        return process.isAlive() && !"Z".equals(state(process.pid()));
    }

    private static String state(long pid) {
        try {
            final String stat = Files.readString(Path.of("/proc/" + pid + "/stat"));
            return stat.substring(stat.lastIndexOf(')') + 2, stat.lastIndexOf(')') + 3);
        } catch (IOException ex) {
            return "gone";
        }
    }

    private static Path recordedHost(final Path directory) {
        try {
            return HostKinds.record(directory, "host").getParent();
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }
}
