package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/**
 * Tests for opening a shell in a running task.
 *
 * <p>The arguments are the whole behaviour: this command replaces its own process with the session,
 * so what it builds is what a person ends up talking to. Getting the program and its arguments
 * joined into one string would have podman look for an executable with spaces in its name, which
 * fails as "no such file" and reads like a broken container.
 */
class TaskAttachCommandTest {

    private final FakeCommandRunner runner = new StoppingCommandRunner();

    private Runnable starting = () -> {};

    private final List<String> attached = new ArrayList<>();

    private final StringWriter err = new StringWriter();

    private final StringWriter out = new StringWriter();

    private boolean terminal;

    private int execExit;

    private Runnable attaching = () -> {};

    private PoreloContext context(Path dir) throws java.io.IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(
                                command -> {
                                    if (command.describe().contains("new-session -d -A")) {
                                        starting.run();
                                    }
                                    return runner.run(command);
                                },
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                command -> {
                                    attaching.run();
                                    attached.addAll(command);
                                    return execExit;
                                })
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        LegacyTaskFixture.record(context, "porelo-uc-shell-1", "uc", "a1b2c3d4e5f6");
        LegacyTaskFixture.record(
                context, "porelo-offlineproj-shell-1", "offlineproj", "a1b2c3d4e5f6");
        return context;
    }

    /** Runs attach with a terminal and exit code supplied by the test. */
    private int run(Path dir, String... arguments) throws java.io.IOException {
        return run(context(dir), arguments);
    }

    private int run(PoreloContext context, String... arguments) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        ((TaskAttachCommand)
                                cmd.getSubcommands()
                                        .get("task")
                                        .getSubcommands()
                                        .get("attach")
                                        .getCommand())
                        .terminal =
                () -> terminal;
        return cmd.execute(arguments);
    }

    // A live session - a second window - vetoes the stop the marker alone would make.
    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "false,false,false,true,false,0,false",
        "true,false,false,true,false,0,true",
        "false,true,false,true,false,0,true",
        "true,false,false,false,false,0,false",
        "false,true,false,false,false,0,false",
        "true,false,false,true,false,130,false",
        "false,true,false,true,false,130,false",
        "true,false,false,true,true,0,false",
        "false,true,false,true,true,0,false",
        "false,false,true,true,false,0,true",
        "false,false,true,true,true,0,false"
    })
    void attachHonorsTheStoredSessionEndChoice(
            boolean stopOnExit,
            boolean endWithAgent,
            boolean reader,
            boolean ended,
            boolean alive,
            int code,
            boolean stops,
            @TempDir Path dir)
            throws java.io.IOException {
        final String container = "porelo-uc-shell-1";
        final PoreloContext context = context(dir);
        if (reader) {
            java.nio.file.Files.createDirectories(
                    new TaskRepositories(context.paths(), container).directory(false));
        }
        final Path state =
                java.nio.file.Files.createDirectories(
                        context.paths().tasks().containerState(container));
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        null,
                        org.fuin.porelo.wire.TaskMode.SHELL,
                        null,
                        null,
                        "",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        org.fuin.porelo.wire.TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        null,
                        stopOnExit,
                        endWithAgent)
                .writeTo(state);
        runner.answering(
                "ps", LegacyTaskFixture.listed(container + "\tUp 4 minutes\n", "a1b2c3d4e5f6"));
        if (!ended) runner.failing("test -f", 1, "");
        if (!alive) runner.failing("has-session", 1, "can't find session: porelo");
        execExit = code;

        assertThat(run(context, "task", "attach", container)).as("%s", err).isEqualTo(code);

        assertThat(runner.lines().stream().anyMatch(line -> line.startsWith("podman stop ")))
                .as("whether the task is stopped")
                .isEqualTo(stops);
        assertThat(runner.lines())
                .as("a session end never removes")
                .noneMatch(line -> line.startsWith("podman rm "));
        if (stops) {
            assertThat(out.toString())
                    .as("the stop is said")
                    .contains(
                            reader ? "it only read, and is stopped" : "session   ended",
                            reader ? "kept      " + container : "stopped   " + container);
            assertThat(context.containers().stateOf("a1b2c3d4e5f6"))
                    .as("the container is stopped")
                    .isEqualTo(org.fuin.porelo.runtime.container.ContainerState.TERMINAL);
            assertThat(state).as("its state is kept").isDirectory();
        } else {
            assertThat(out.toString())
                    .as("nothing is said stopped")
                    .doesNotContain("stopped   ")
                    .doesNotContain("is stopped");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 130, 143})
    void aSessionThatAgentSignalEndedIsSaidInterruptedAndOneThatWasLeftIsNot(
            int code, @TempDir Path dir) throws java.io.IOException {
        final String container = "porelo-uc-shell-1";
        final PoreloContext context = context(dir);
        final Path state =
                java.nio.file.Files.createDirectories(
                        context.paths().tasks().containerState(container));
        java.nio.file.Files.writeString(
                state.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\":11,\"agent\":\"preview\",\"mode\":\"agent\","
                        + "\"stopOnExit\":true,\"endWithAgent\":true}");
        runner.answering(
                "ps", LegacyTaskFixture.listed(container + "\tUp 4 minutes\n", "a1b2c3d4e5f6"));
        execExit = code;
        // Its only window closed: tmux has no session left.
        runner.failing("has-session", 1, "");

        assertThat(run(context, "task", "attach", container)).as("%s", err).isEqualTo(code);

        if (code >= 128) {
            assertThat(out.toString())
                    .as("a signalled agent is interrupted, naming it and the running task")
                    .contains(
                            "interrupted  preview was interrupted (exit " + code + ")",
                            container + " is still running")
                    .doesNotContain("detached");
        } else {
            assertThat(out.toString())
                    .as("an ordinary exit ends the session and says nothing of interruption")
                    .doesNotContain("interrupted")
                    .contains("session   ended");
        }
        assertThat(runner.lines())
                .as("an interrupted session leaves the task running")
                .noneMatch(line -> code >= 128 && line.startsWith("podman stop "));
    }

    @Test
    void aShellSessionInterruptedNamesNoAgent(@TempDir Path dir) throws java.io.IOException {
        // A shell task records an agent too; none ran in its session, so none was interrupted.
        final String container = "porelo-uc-shell-1";
        final PoreloContext context = context(dir);
        final Path state =
                java.nio.file.Files.createDirectories(
                        context.paths().tasks().containerState(container));
        java.nio.file.Files.writeString(
                state.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\":11,\"agent\":\"preview\",\"mode\":\"shell\",\"stopOnExit\":true}");
        runner.answering(
                "ps", LegacyTaskFixture.listed(container + "\tUp 4 minutes\n", "a1b2c3d4e5f6"));
        execExit = 130;

        assertThat(run(context, "task", "attach", container)).as("%s", err).isEqualTo(130);

        assertThat(out.toString())
                .as("the session is what was interrupted, not the recorded agent")
                .contains("the session was interrupted (exit 130)")
                .doesNotContain("preview was interrupted");
    }

    @Test
    void attachReportsAStopThatTheRuntimeRefuses(@TempDir Path dir) throws java.io.IOException {
        final String container = "porelo-uc-shell-1";
        final PoreloContext context = context(dir);
        final Path state =
                java.nio.file.Files.createDirectories(
                        context.paths().tasks().containerState(container));
        java.nio.file.Files.writeString(
                state.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\":11,\"mode\":\"shell\",\"stopOnExit\":true}");
        runner.answering(
                "ps", LegacyTaskFixture.listed(container + "\tUp 4 minutes\n", "a1b2c3d4e5f6"));
        runner.failing("podman stop", 125, "runtime refused");
        runner.failing("has-session", 1, "can't find session: porelo");

        assertThat(run(context, "task", "attach", container)).isEqualTo(70);

        assertThat(err.toString())
                .contains("was not stopped", "still running: container " + container);
        assertThat(out.toString()).doesNotContain("stopped   " + container);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aSessionMadeAnewForAChosenTaskSaysWhenItsShellReturns(
            boolean stopOnExit, @TempDir Path dir) throws java.io.IOException {
        final String container = "porelo-uc-shell-1";
        final PoreloContext context = context(dir);
        final Path state =
                java.nio.file.Files.createDirectories(
                        context.paths().tasks().containerState(container));
        java.nio.file.Files.writeString(
                state.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\":11,\"mode\":\"shell\",\"stopOnExit\":" + stopOnExit + "}");
        runner.answering(
                "ps", LegacyTaskFixture.listed(container + "\tUp 4 minutes\n", "a1b2c3d4e5f6"));
        runner.failing("test -f", 1, "");

        assertThat(run(context, "task", "attach", container)).isZero();

        // The last argument is the window's script when one is given, so a session made anew
        // writes the marker only a returned shell writes.
        final boolean marks =
                attached.getLast()
                        .endsWith(": > " + org.fuin.porelo.runtime.Containerfile.SESSION_ENDED);
        assertThat(marks).isEqualTo(stopOnExit);
    }

    private Path settling(final PoreloContext context, final String container)
            throws java.io.IOException {
        final Path state =
                java.nio.file.Files.createDirectories(
                        context.paths().tasks().containerState(container));
        java.nio.file.Files.writeString(
                state.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\":11,\"mode\":\"shell\",\"whenSettled\":\"remove\"}");
        runner.answering(
                "ps", LegacyTaskFixture.listed(container + "\tUp 4 minutes\n", "a1b2c3d4e5f6"));
        return state;
    }

    // Harm: a comment of a finished reading task waits, and leaving its shell stops the task.
    @Test
    void leavingATaskThatEndsBySettlingLeavesItsEndToTheDaemon(@TempDir final Path dir)
            throws java.io.IOException {
        final String container = "porelo-uc-shell-1";
        final PoreloContext context = context(dir);
        settling(context, container);
        java.nio.file.Files.createDirectories(
                new TaskRepositories(context.paths(), container).directory(false));
        // The script that starts a session asks for one itself, so its answer comes first.
        runner.answering("new-session -d -A", "");
        runner.failing("has-session", 1, "can't find session: porelo");

        assertThat(run(context, "task", "attach", container)).as("%s", err).isZero();

        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman stop "));
        assertThat(out.toString()).contains("porelod ends " + container);
    }

    // Harm: the daemon ends the task between its last check and the session a person starts.
    @Test
    void theSessionOfATaskThatEndsBySettlingIsStartedUnderTheLockItsEndTakes(
            @TempDir final Path dir) throws java.io.IOException {
        final String container = "porelo-uc-shell-1";
        final PoreloContext context = context(dir);
        final Path lock = settling(context, container).resolve(".session.lock");
        // The script that starts a session asks for one itself, so its answer comes first.
        runner.answering("new-session -d -A", "");
        runner.failing("has-session", 1, "can't find session: porelo");
        final List<Boolean> free = new ArrayList<>();
        starting = () -> free.add(org.fuin.porelo.app.account.FileLocks.free(lock));
        attaching = starting;

        assertThat(run(context, "task", "attach", container)).as("%s", err).isZero();

        assertThat(free)
                .as("the lock is free: while the session is started, while the person is in it")
                .containsExactly(false, true);
    }

    // Harm: a person is put before a dead terminal, or the agent starts in a task that is gone.
    @Test
    void aTaskThatEndedBeforeItsSessionStartedIsNotGoneInto(@TempDir final Path dir)
            throws java.io.IOException {
        final String container = "porelo-uc-shell-1";
        final PoreloContext context = context(dir);
        settling(context, container);
        // The script that starts a session asks for one itself, so its answer comes first.
        runner.failing("new-session -d -A", 125, "container is not running");
        runner.failing("has-session", 1, "can't find session: porelo");

        assertThat(run(context, "task", "attach", container)).isEqualTo(69);

        assertThat(runner.lines()).anyMatch(line -> line.contains("new-session -d -A"));
        assertThat(attached).isEmpty();
        assertThat(err.toString()).contains(container, "may just have ended by itself");
    }

    /** The attach command restores the terminal after either podman exit status. */
    @ParameterizedTest
    @ValueSource(ints = {0, 125})
    void returnsTheTerminalAfterAttachingToAnExistingSession(int code, @TempDir Path dir)
            throws java.io.IOException {
        runner.answering(
                "ps",
                LegacyTaskFixture.listed("porelo-uc-shell-1\tUp 4 minutes\n", "a1b2c3d4e5f6"));
        runner.answering("stty -g", "saved-settings\n");
        terminal = true;
        execExit = code;

        assertThat(run(dir, "task", "attach", "porelo-uc-shell-1"))
                .as("attach preserves the session's exit code")
                .isEqualTo(code);

        assertThat(attached)
                .as("the existing tmux session is attached")
                .contains(org.fuin.porelo.runtime.PodmanSessions.SESSION_START);
        assertThat(runner.only("stty \"$1\"").arguments())
                .as("the terminal settings saved before attach are restored")
                .endsWith("saved-settings");
        assertThat(out.toString())
                .as("attach resets every terminal mode on its output stream")
                .isEqualTo(TerminalAttachTest.RESETS);
    }

    @Test
    void attachesToASessionThatIsFoundAgainOnReturn(@TempDir Path dir) throws java.io.IOException {

        // 'new-session -A' is attach-or-create in one call, so coming back and starting for the
        // first time are the same operation - and the one that matters is exercised every time
        // rather than only once.
        runner.answering(
                "ps",
                LegacyTaskFixture.listed("porelo-uc-shell-1\tUp 4 minutes\n", "a1b2c3d4e5f6"));

        assertThat(run(dir, "task", "attach", "porelo-uc-shell-1")).isZero();

        assertThat(attached)
                .containsSubsequence(
                        "exec",
                        "--user",
                        "root",
                        "--interactive",
                        "--tty",
                        "porelo-uc-shell-1",
                        "sh",
                        "-c",
                        org.fuin.porelo.runtime.PodmanSessions.SESSION_START);
    }

    @Test
    void theSessionReadsNoStartFileTheTaskWrote(@TempDir Path dir) throws java.io.IOException {

        // What the session's first window runs goes through a shell, and a shell reads the file
        // BASH_ENV or ENV names: both empty, so a file the agent wrote never sets what the next
        // start runs with.
        runner.answering(
                "ps",
                LegacyTaskFixture.listed("porelo-uc-shell-1\tUp 4 minutes\n", "a1b2c3d4e5f6"));

        assertThat(run(dir, "task", "attach", "porelo-uc-shell-1")).isZero();

        assertThat(attached.subList(0, attached.indexOf("porelo-uc-shell-1")))
                .containsSubsequence("--env", "BASH_ENV=", "--env", "ENV=");
    }

    @Test
    void keepsTheProgramAndItsArgumentsApart(@TempDir Path dir) throws java.io.IOException {

        // Joined into one string, podman looks for an executable called "tmux new-session -A -s
        // porelo" and fails with "no such file" - which reads as a broken container rather than as
        // a mistake here.
        runner.answering(
                "ps",
                LegacyTaskFixture.listed("porelo-uc-shell-1\tUp 4 minutes\n", "a1b2c3d4e5f6"));

        run(dir, "task", "attach", "porelo-uc-shell-1");

        assertThat(
                        attached.subList(
                                0,
                                attached.indexOf(
                                        org.fuin.porelo.runtime.PodmanSessions.SESSION_START)))
                // Porelo's own shell line that sets the memory score and hands on what follows it.
                .filteredOn(argument -> !argument.endsWith("; exec \"$@\""))
                .noneMatch(argument -> argument.contains(" "));
        assertThat(attached).contains(org.fuin.porelo.runtime.PodmanSessions.SESSION_START);
    }

    @Test
    void aStoppedTaskIsSentToStartRatherThanToTheList(@TempDir Path dir)
            throws java.io.IOException {

        // Two different things a person has to do next. "No such task" would send somebody looking
        // at the list for something that is right there, stopped.
        runner.answering(
                "ps",
                LegacyTaskFixture.listed(
                        "porelo-uc-shell-1\tExited (0) 2 minutes ago\n", "a1b2c3d4e5f6"));

        assertThat(run(dir, "task", "attach", "porelo-uc-shell-1")).isEqualTo(69);
        assertThat(err.toString()).contains("is not running").contains("porelo task start");
        assertThat(attached).as("nothing was attached to").isEmpty();
    }

    @Test
    void aTaskThatIsNotThereNamesTheOnesThereAre(@TempDir Path dir) throws java.io.IOException {

        // It named 'porelo task list' to type; the list is what was wanted, so it is said instead.
        runner.answering("ps", LegacyTaskFixture.listed("", "a1b2c3d4e5f6"));

        assertThat(run(dir, "task", "attach", "porelo-uc-shell-1")).isEqualTo(69);
        assertThat(err.toString()).contains("no task called").contains("there is no task here");
    }

    @Test
    void doesNotAskAScriptWhetherToStartAStoppedTask() {

        // The gate that matters. This command is also how a script gets into a task, and one that
        // finds it stopped must fail rather than wait for an answer nobody will type.
        assertThat(new TaskAttachCommand().offerToStart(new PrintWriter(new StringWriter()), null))
                .isFalse();
    }

    @Test
    void takesSilenceAsYesButEndOfInputAsNo() {

        // Yes is the default because the question only exists after somebody asked to attach - the
        // answer is implied and the prompt is there to say what it costs. Ctrl-D is not that: end
        // of input answers nothing, and nothing is not consent.
        assertThat(TaskAttachCommand.consented("")).isTrue();
        assertThat(TaskAttachCommand.consented("y")).isTrue();
        assertThat(TaskAttachCommand.consented("YES")).isTrue();
        assertThat(TaskAttachCommand.consented(" y ")).isTrue();
        assertThat(TaskAttachCommand.consented("n")).isFalse();
        assertThat(TaskAttachCommand.consented("no")).isFalse();
        assertThat(TaskAttachCommand.consented(null)).as("end of input is not consent").isFalse();
        assertThat(TaskAttachCommand.consented("maybe")).as("only yes is yes").isFalse();
    }

    @Test
    void somethingThatIsNotATaskIsRefusedOnItsNameAlone(@TempDir Path dir)
            throws java.io.IOException {

        // The refusal is decided by the name, before anything about the machine is consulted. What
        // follows it is a listing, offered because somebody who typed a name that is not a task is
        // exactly who needs to see the ones that are - and it is read-only. A podman that cannot
        // answer costs nothing here: the offer swallows it and the refusal stands.
        assertThat(run(dir, "task", "attach", "some-other-container")).isEqualTo(69);
        assertThat(attached).as("nothing is attached to a name that is not a task").isEmpty();
        assertThat(runner.lines())
                .as("only ever asked to list, never to act")
                .allMatch(line -> line.startsWith("podman ps"));
    }

    @Test
    void aTaskOfProjectPoreloUnderItsNewNameIsAttached(@TempDir Path dir)
            throws java.io.IOException {
        // Refused by its beginning as no task, porelo_pi could not be gone into at all.
        runner.answering(
                "ps",
                "porelo_pi\tUp 4 minutes\t1700000000\t0\tporelo\tguarded\tporelo\t\t"
                        + "a1b2c3d4e5f6\tpi\n");
        TaskIdentityFixture.running(
                new PoreloPaths(
                        XdgPaths.of(
                                name ->
                                        switch (name) {
                                            case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                            case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                            default -> null;
                                        },
                                dir),
                        dir.resolve("bin")),
                "porelo_pi",
                "porelo",
                "pi",
                "a1b2c3d4e5f6");

        assertThat(run(dir, "task", "attach", "porelo_pi")).as("%s", err).isZero();
        assertThat(attached)
                .as("the task's session")
                .contains("porelo_pi", org.fuin.porelo.runtime.PodmanSessions.SESSION_START);
    }

    @Test
    void anOfflineProjectIsNotRefused(@TempDir Path dir) throws java.io.IOException {

        // The class governs egress - what resolves and what leaves - and a person typing in a
        // container is neither. Offline is precisely the case where somebody has to work by hand,
        // because the agent reaches nothing; refusing would remove the only way in.
        runner.answering(
                "ps",
                LegacyTaskFixture.listed(
                        "porelo-offlineproj-shell-1\tUp 4 minutes\n", "a1b2c3d4e5f6"));

        assertThat(run(dir, "task", "attach", "porelo-offlineproj-shell-1")).isZero();
        assertThat(attached).contains(org.fuin.porelo.runtime.PodmanSessions.SESSION_START);
    }

    @Test
    void readsThePinnedConfigurationRatherThanWhateverIsAround(@TempDir Path dir)
            throws java.io.IOException {

        // What a session remembers IS the answer to "what may re-entering claim". Left to tmux's
        // own search it would come from the image, or a dotfile, or a default nobody chose - and
        // then the one process that has to state the figure does not know it.
        runner.answering(
                "ps",
                LegacyTaskFixture.listed("porelo-uc-shell-1\tUp 4 minutes\n", "a1b2c3d4e5f6"));

        run(dir, "task", "attach", "porelo-uc-shell-1");

        assertThat(attached).contains(org.fuin.porelo.runtime.PodmanSessions.SESSION_START);
        assertThat(org.fuin.porelo.runtime.PodmanSessions.SESSION_START)
                .contains(" -f /etc/porelo/tmux.conf ");
    }

    /** Harm: what a task did after an attach brought it back would be in no line of the log. */
    @Test
    void anAttachThatBringsATaskBackOpensOneRunThatItsStopEnds(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir).recognizingTasks();
        org.fuin.porelo.wire.Sidecar.recordId(
                context.paths().tasks().containerState("porelo-uc-shell-1"), "a1b2c3d4e5f6");
        java.nio.file.Files.copy(
                context.paths().tasks().taskRecord("porelo-uc-shell-1").resolve("sidecar.json"),
                context.paths()
                        .tasks()
                        .containerState("porelo-uc-shell-1")
                        .resolve("sidecar.json"));
        runner.answering(
                "ps", LegacyTaskFixture.listed("porelo-uc-shell-1\tExited (0)\n", "a1b2c3d4e5f6"));
        LegacyTaskFixture.resolverAndProxy(context, "porelo-uc-shell-1");
        runner.answering("{{.Id}}", "a1b2c3d4e5f6");
        runner.answering("{{.State.Pid}}", ProcessHandle.current().pid() + " a1b2c3d4e5f6");
        final TaskRunRecords records = new TaskRunRecords(context);
        records.started(
                "porelo-uc-shell-1", "uc", null, java.util.Map.of(), "an-agent", null, "default");
        records.stopped("porelo-uc-shell-1");
        final TaskAttachCommand attach =
                new TaskAttachCommand() {
                    @Override
                    boolean offerToStart(
                            final PrintWriter asked,
                            final java.io.@org.jspecify.annotations.Nullable Console tty) {
                        return true;
                    }
                };
        attach.setContext(context);
        attach.terminal = () -> false;
        final CommandLine cmd = new CommandLine(attach);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        assertThat(cmd.execute("porelo-uc-shell-1")).as("%s", err).isZero();
        assertThat(attached).as("it went in").isNotEmpty();
        new TaskControl(context).stop("porelo-uc-shell-1");

        assertThat(
                        org.fuin.porelo.app.base.EventLog.of(context).entries(null).stream()
                                .map(line -> line.get("kind")))
                .containsExactly(
                        "task-created",
                        "run-started",
                        "task-stopped",
                        "run-numbers",
                        "run-started",
                        "task-stopped",
                        "run-numbers");
    }

    // Harm: a person goes into a task that lost the directory it works in, and does not see it.
    @Test
    void anAttachToAStoppedTaskWhoseDirectoryOfTheHostIsGoneStartsNothing(@TempDir final Path dir)
            throws Exception {
        final String container = "porelo-uc-shell-1";
        final PoreloContext context = context(dir);
        org.fuin.porelo.wire.Sidecar.recordId(
                context.paths().tasks().containerState(container), "a1b2c3d4e5f6");
        LegacyTaskFixture.resolverAndProxy(context, container);
        runner.answering(
                "ps", LegacyTaskFixture.listed(container + "\tExited (0)\n", "a1b2c3d4e5f6"));
        runner.answering("{{.Id}}", "a1b2c3d4e5f6");
        runner.answering("GraphRoot", dir.resolve("storage/overlay").toString());
        runner.answering("RunRoot", dir.resolve("running").toString());
        final Path shared = java.nio.file.Files.createDirectory(dir.toRealPath().resolve("shared"));
        try (var pinned =
                org.fuin.porelo.app.taskstate.HostDirectories.of(context).open(shared.toString())) {
            pinned.take(231000, container, java.time.Instant.EPOCH).made("a1b2c3d4e5f6");
        }
        java.nio.file.Files.move(shared, shared.resolveSibling("moved"));
        final TaskAttachCommand attach =
                new TaskAttachCommand() {
                    @Override
                    boolean offerToStart(
                            final PrintWriter asked,
                            final java.io.@org.jspecify.annotations.Nullable Console tty) {
                        return true;
                    }
                };
        attach.setContext(context);
        attach.terminal = () -> false;
        final CommandLine cmd = new CommandLine(attach);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        assertThat(cmd.execute(container)).isEqualTo(64);

        assertThat(out.toString() + err).contains(shared.toString());
        assertThat(attached).as("it went in").isEmpty();
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman start"));
    }

    @Test
    void theOfferToStartIsOneWaitOfThatTask() {
        // Named after no task, the wait could not be told from another command's.
        final TaskAttachCommand attach = new TaskAttachCommand();
        new CommandLine(attach).parseArgs("porelo-uc-shell-1");
        final StringWriter shown = new StringWriter();
        try (org.fuin.porelo.testing.StepLines steps = new org.fuin.porelo.testing.StepLines()) {
            assertThat(attach.askedToStart(new PrintWriter(shown), () -> "n")).isEqualTo("n");

            assertThat(shown).asString().contains("porelo-uc-shell-1 is not running.");
            assertThat(steps.lines())
                    .isEqualTo(
                            org.fuin.porelo.testing.StepLines.pair(
                                    "porelo-uc-shell-1", "wait-question", "ok"));
        }
    }
}
