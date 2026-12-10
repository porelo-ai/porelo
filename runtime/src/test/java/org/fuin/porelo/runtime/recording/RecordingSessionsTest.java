package org.fuin.porelo.runtime.recording;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.runtime.NotATaskException;
import org.fuin.porelo.runtime.container.Screen;
import org.fuin.porelo.runtime.container.SessionState;
import org.fuin.porelo.runtime.container.TaskSessions;
import org.fuin.porelo.runtime.container.TaskSessionsContract;
import org.fuin.porelo.runtime.container.Terminal;
import org.junit.jupiter.api.Test;

/** Runs the {@link TaskSessions} contract against the recording runtime, in memory. */
class RecordingSessionsTest extends TaskSessionsContract {

    private RecordingRuntime runtime = new RecordingRuntime();

    @Override
    protected TaskSessions given(final Session session) {
        runtime = new RecordingRuntime();
        final RecordingRuntime.Task task = new RecordingRuntime.Task(TASK, "a1b2c3");
        task.session = session.state() == SessionState.ALIVE;
        task.unanswered = session.state() == SessionState.UNKNOWN;
        task.returned = session.marked();
        task.screen.addAll(session.screen());
        runtime.state().tasks.put(TASK, task);
        return runtime.sessions();
    }

    @Override
    protected List<String> received() {
        return runtime.state().tasks.values().stream()
                .flatMap(task -> task.received.stream())
                .toList();
    }

    @Test
    void recordsEachCallByItsMethodAndTheContainerItNamed() {
        final TaskSessions sessions = given(LIVE);

        sessions.open(TASK, null, List.of());
        sessions.state(TASK);
        sessions.ended(TASK);
        sessions.screen(TASK, 2, false);
        sessions.shown(TASK);
        sessions.type(TASK, "marker");
        sessions.enter(TASK);
        sessions.attach(TASK, "/bin/bash", null, null, List.of());
        sessions.attach(TASK, List.of("/bin/bash"), List.of());
        sessions.state(UNRECORDED);

        assertThat(runtime.state().asked)
                .containsExactly(
                        "open " + TASK,
                        "state " + TASK,
                        "ended " + TASK,
                        "screen " + TASK,
                        "shown " + TASK,
                        "type " + TASK,
                        "enter " + TASK,
                        "attach " + TASK,
                        "attach " + TASK,
                        "state " + UNRECORDED);
    }

    @Test
    void aGoneSessionReceivesNothing() {
        final TaskSessions sessions = given(new Session(SessionState.GONE, false, List.of()));

        assertThat(sessions.type(TASK, "marker")).isFalse();
        assertThat(sessions.enter(TASK)).isFalse();
        assertThat(received()).isEmpty();
    }

    @Test
    void readsAtLeastOneLineAndKeepsTheEscapesOnlyWhenAsked() {
        final TaskSessions sessions =
                given(
                        new Session(
                                SessionState.ALIVE,
                                false,
                                List.of("older", "\u001b[1mbold\u001b[0m", "")));

        assertThat(sessions.screen(TASK, 0, false)).isEqualTo(new Screen(List.of("bold"), true));
        assertThat(sessions.screen(TASK, 1, true).lines())
                .containsExactly("\u001b[1mbold\u001b[0m");
    }

    @Test
    void aNameNoTaskHoldsGetsNoTerminal() {
        final TaskSessions sessions = given(LIVE);

        assertThatThrownBy(() -> sessions.open(UNRECORDED, null, List.of()))
                .isInstanceOf(NotATaskException.class);
        assertThatThrownBy(() -> sessions.attach(UNRECORDED, List.of("/bin/bash"), List.of()))
                .isInstanceOf(NotATaskException.class);
        assertThatThrownBy(() -> sessions.attach(UNRECORDED, "/bin/bash", null, null, List.of()))
                .isInstanceOf(NotATaskException.class);
    }

    @Test
    void eachTerminalHandsTheVerbTheTaskTheVariablesAndWhatTheSessionRuns() {
        final TaskSessions sessions = given(LIVE);
        final List<String> environment = List.of("PORELO_MARKER=one", "PORELO_OTHER=two");

        assertThat(arguments(sessions.open(TASK, "echo marker", environment)))
                .as("open")
                .containsExactly(
                        "open", TASK, "PORELO_MARKER=one", "PORELO_OTHER=two", "echo marker");
        assertThat(arguments(sessions.open(TASK, null, List.of())))
                .as("open without a script")
                .containsExactly("open", TASK);
        assertThat(arguments(sessions.attach(TASK, "/bin/bash", "an-agent", "p/t", environment)))
                .as("attach with a shell, a command and a label")
                .containsExactly(
                        "attach",
                        TASK,
                        "PORELO_MARKER=one",
                        "PORELO_OTHER=two",
                        "/bin/bash",
                        "an-agent",
                        "p/t");
        assertThat(arguments(sessions.attach(TASK, "/bin/bash", null, null, List.of())))
                .as("attach with a shell alone")
                .containsExactly("attach", TASK, "/bin/bash");
        assertThat(arguments(sessions.attach(TASK, List.of("echo", "marker"), environment)))
                .as("attach with a command")
                .containsExactly(
                        "attach", TASK, "PORELO_MARKER=one", "PORELO_OTHER=two", "echo", "marker");
    }

    @Test
    void aLoginContainerGetsATerminalAsPodmanPassesItsNameThrough() {
        final TaskSessions sessions = given(LIVE);
        final String login = "porelo-login-1700000000000";
        runtime.state().logins.put(login, new RecordingRuntime.Task(login, "b0b0b0"));

        assertThat(arguments(sessions.attach(login, List.of("echo", "marker"), List.of())))
                .containsExactly("attach", login, "echo", "marker");
    }

    @Test
    void aTaskPoreloDidNotRecordHasNoSessionToAskOrToAttachTo() {
        final TaskSessions sessions = given(LIVE);
        final RecordingRuntime.Task unrecorded = new RecordingRuntime.Task(UNRECORDED, "ffff00");
        unrecorded.recorded = false;
        unrecorded.session = true;
        runtime.state().tasks.put(UNRECORDED, unrecorded);

        assertThat(sessions.state(UNRECORDED)).isEqualTo(SessionState.UNKNOWN);
        assertThat(sessions.type(UNRECORDED, "marker")).isFalse();
        assertThatThrownBy(() -> sessions.open(UNRECORDED, null, List.of()))
                .isInstanceOf(NotATaskException.class);
        assertThat(unrecorded.received).isEmpty();
    }

    /** What a terminal hands the caller's exec, which runs nothing here. */
    private static List<String> arguments(final Terminal terminal) {
        final List<List<String>> ran = new ArrayList<>();
        terminal.run(
                arguments -> {
                    ran.add(List.copyOf(arguments));
                    return 0;
                });
        assertThat(ran).as("run once").hasSize(1);
        return ran.getFirst();
    }
}
