package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.runtime.container.AgentExit;
import org.fuin.porelo.runtime.container.SessionState;
import org.fuin.porelo.runtime.container.TaskSessions;
import org.fuin.porelo.runtime.container.TaskSessionsContract;
import org.fuin.porelo.runtime.container.Terminal;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runs the {@link TaskSessions} contract against podman, over a fake command runner. */
class PodmanSessionsTest extends TaskSessionsContract {

    /** The id Porelo recorded for the task. */
    private static final String ID = "a1b2c3";

    private FakeCommandRunner runner = new FakeCommandRunner();

    @Override
    protected TaskSessions given(final Session session) {
        runner = new FakeCommandRunner();
        switch (session.state()) {
            case ALIVE -> runner.answering("has-session", "");
            case GONE -> runner.failing("has-session", 1, "can't find session: porelo");
            case UNKNOWN -> runner.failing("has-session", 125, "Error: cannot exec");
        }
        if (session.marked()) {
            runner.answering("test -f", "");
        } else {
            runner.failing("test -f", 1, "");
        }
        if (session.state() == SessionState.ALIVE) {
            runner.answering("capture-pane", String.join("\n", session.screen()));
        } else {
            runner.failing("capture-pane", 1, "can't find session: porelo");
        }
        return runtime(name -> null).sessions();
    }

    @Override
    protected List<String> received() {
        final List<String> keys = new ArrayList<>();
        for (final Command command : runner.invocations()) {
            final List<String> arguments = command.arguments();
            if (arguments.contains("send-keys")) {
                final int literal = arguments.indexOf("-l");
                keys.add(arguments.get(literal < 0 ? arguments.size() - 1 : literal + 1));
            }
        }
        return keys;
    }

    /**
     * The runtime over this test's runner, recognizing the task, with an environment of its own.
     */
    private Podman runtime(final java.util.function.UnaryOperator<String> environment) {
        return new Podman(runner, "podman", null, environment).recognizing(Map.of(TASK, ID)::get);
    }

    /** What a terminal runs, read by running it with an exec that records. */
    private static List<String> arguments(final Terminal terminal) {
        final List<List<String>> ran = new ArrayList<>();
        terminal.run(
                arguments -> {
                    ran.add(arguments);
                    return 0;
                });
        return ran.getFirst();
    }

    @Test
    void anOpenedSessionIsToldTheTerminalTheContainerCanResolve() {

        // The caller once asked for the terminal itself and passed podman's options in; the
        // sessions ask now, so no caller holds an argument list.
        runner.answering("infocmp xterm-256color", "");
        final TaskSessions sessions =
                runtime(name -> "TERM".equals(name) ? "xterm-256color" : null).sessions();

        final List<String> start = arguments(sessions.open(TASK, null, List.of()));

        assertThat(start.subList(0, start.indexOf(ID)))
                .containsSubsequence("--env", "TERM=xterm-256color");
    }

    @Test
    void howTheSessionsAgentEndedIsReadOnlyFromWhatItsScriptWrites() {
        runner.answering("head -c", "137 2026-11-14T09:00:00Z");
        assertThat(runtime(name -> null).sessions().agentExit(TASK))
                .isEqualTo(new AgentExit(137, Instant.parse("2026-11-14T09:00:00Z")));
        runner = new FakeCommandRunner().answering("head -c", "0 2026-11-14T09:00:00.123456789Z");
        assertThat(runtime(name -> null).sessions().agentExit(TASK))
                .isEqualTo(new AgentExit(0, Instant.parse("2026-11-14T09:00:00.123456789Z")));

        // The file is the agent's to write: nothing it puts there fails a listing.
        for (final String other : List.of("", "137", "x y", "99999 2026-11-14T09:00:00Z")) {
            runner = new FakeCommandRunner().answering("head -c", other);
            assertThat(runtime(name -> null).sessions().agentExit(TASK)).as(other).isNull();
        }
        runner = new FakeCommandRunner().answering("head -c", "137 soon");
        assertThat(runtime(name -> null).sessions().agentExit(TASK))
                .isEqualTo(new AgentExit(137, null));
        runner = new FakeCommandRunner().failing("head -c", 1, "No such file or directory");
        assertThat(runtime(name -> null).sessions().agentExit(TASK)).as("it goes on").isNull();
    }

    @Test
    void theVariablesAnAttachIsGivenAreExecOptionsBeforeTheContainer() {
        final TaskSessions sessions = runtime(name -> null).sessions();

        for (final Terminal terminal :
                List.of(
                        sessions.open(TASK, null, List.of("PORELO_MARKER=one")),
                        sessions.attach(TASK, List.of("/bin/bash"), List.of("PORELO_MARKER=one")),
                        sessions.attach(
                                TASK,
                                "/bin/bash",
                                "an-agent",
                                "p/t",
                                List.of("PORELO_MARKER=one")))) {
            final List<String> attach = arguments(terminal);
            assertThat(attach.subList(0, attach.indexOf(ID)))
                    .as(String.join(" ", attach))
                    .containsSubsequence("--env", "PORELO_MARKER=one");
        }
    }

    @Test
    void anAttachThatRunsACommandJoinsTheTasksOneSession() {

        // Inside the task's one session rather than beside it: a plain exec ran the agent as a
        // child
        // of the person's terminal, and closing the window took the agent with it.
        final List<String> attach =
                arguments(
                        runtime(name -> null)
                                .sessions()
                                .attach(TASK, "/bin/bash", "an-agent", "p/t", List.of()));

        assertThat(attach)
                .containsSubsequence("exec", "--user", "root", "--interactive", "--tty")
                .containsSubsequence(
                        ID,
                        "sh",
                        "-c",
                        PodmanSessions.SESSION_START,
                        "porelo-session",
                        PodmanSessions.attachScript("/bin/bash", "an-agent", "p/t"));
    }

    // Harm: a session started at once that waits on a terminal nobody holds, or whose window is not
    // the one an attach makes.
    @Test
    void aSessionStartedWithNoTerminalRunsTheAttachWindowDetachedAndSaysItsExit() {
        runner.failing("new-session -d -A", 7, "");

        final int code =
                runtime(name -> null).sessions().start(TASK, "/bin/bash", "an-agent", "p/t");

        assertThat(code).as("the runtime's own exit").isEqualTo(7);
        final List<String> start = runner.only("new-session -d -A").arguments();
        assertThat(start)
                .containsSubsequence("exec", "--user", "root")
                .doesNotContain("--interactive", "--tty")
                .containsSubsequence(
                        ID,
                        "sh",
                        "-c",
                        PodmanSessions.SESSION_START.replace("new-session -A", "new-session -d -A"),
                        "porelo-session",
                        PodmanSessions.attachScript("/bin/bash", "an-agent", "p/t"));
    }

    // Harm: a prompt that a quote, a command substitution or a line break takes apart in the
    // detached start, so the window runs something else than an attach's would.
    @Test
    void aSessionStartedWithNoTerminalRunsWhatAnAttachRunsWhateverItsPromptHolds() {
        final String prompt = "it's \"quoted\", $(echo marker)\nand a second line";
        final String command = ShellWords.quote(List.of("an-agent", prompt));
        final PodmanSessions sessions = (PodmanSessions) runtime(name -> null).sessions();

        sessions.start(TASK, "/bin/bash", command, "p/t");
        final List<String> started = runner.only("new-session -d -A").arguments();
        final List<String> attached =
                new ArrayList<>(
                        arguments(sessions.attach(TASK, "/bin/bash", command, "p/t", List.of())));
        attached.removeAll(List.of("--interactive", "--tty"));
        attached.replaceAll(
                argument ->
                        argument.equals(PodmanSessions.SESSION_START)
                                ? PodmanSessions.SESSION_START.replace(
                                        "new-session -A", "new-session -d -A")
                                : argument);

        assertThat(started).as("as an attach, but detached").isEqualTo(attached);
        assertThat(started.getLast())
                .as("the prompt whole, in the window's script")
                .isEqualTo(PodmanSessions.attachScript("/bin/bash", command, "p/t"))
                .contains("'" + prompt.replace("'", "'\\''") + "'");
    }

    // Harm: an agent whose git waits in less for a key nobody presses stands still.
    @Test
    void theAgentsGitPagesThroughCatAndThePersonsShellAsItDid(@TempDir final Path directory)
            throws Exception {
        assertThat(pagers(directory, null)).containsExactly("agent cat", "shell unset");
        assertThat(pagers(directory, "delta"))
                .as("a pager the project sets stays")
                .containsExactly("agent delta", "shell delta");
    }

    /** What git's pager is in the window's command and in the shell after it. */
    private static List<String> pagers(final Path directory, final @Nullable String set)
            throws Exception {
        final Path shell =
                Files.writeString(
                        directory.resolve("shell"),
                        "#!/bin/sh\necho \"shell ${GIT_PAGER-unset}\"\n");
        shell.toFile().setExecutable(true);
        final String script =
                PodmanSessions.attachScript(
                                shell.toString(),
                                "sh -c 'echo; echo \"agent ${GIT_PAGER-unset}\"'",
                                null)
                        .replace(
                                Containerfile.SESSION_ENDED, directory.resolve("ended").toString());
        final ProcessBuilder builder =
                new ProcessBuilder("/bin/sh", "-c", script).redirectErrorStream(true);
        builder.environment().remove("GIT_PAGER");
        if (set != null) {
            builder.environment().put("GIT_PAGER", set);
        }
        final Process process = builder.start();
        final String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as(output).isZero();
        return output.lines()
                .map(line -> line.replaceAll("\\x1b\\[[?0-9]*[a-zA-Z]", ""))
                .filter(line -> line.startsWith("agent ") || line.startsWith("shell "))
                .toList();
    }

    @Test
    void theDrawnWindowIsReadAsRootWithoutItsHistory() {
        runner.answering("capture-pane", "drawn\n");

        assertThat(runtime(name -> null).sessions().shown(TASK)).isEqualTo("drawn\n");
        final List<String> capture = runner.only("capture-pane").arguments();
        assertThat(capture.subList(capture.indexOf("capture-pane"), capture.size()))
                .as("the window as drawn: no history, no escapes")
                .containsExactly("capture-pane", "-p", "-J", "-t", Containerfile.SESSION);
        assertThat(capture)
                .containsSubsequence(
                        "exec",
                        "--user",
                        "root",
                        ID,
                        "tmux",
                        "-S",
                        Containerfile.TMUX_SOCKET,
                        "capture-pane",
                        "-p",
                        "-J",
                        "-t",
                        Containerfile.SESSION);
    }
}
