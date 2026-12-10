package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.runtime.container.SessionState;
import org.fuin.porelo.runtime.container.TaskSessions;
import org.fuin.porelo.runtime.container.TaskSessionsContract;
import org.fuin.porelo.runtime.container.Terminal;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;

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
