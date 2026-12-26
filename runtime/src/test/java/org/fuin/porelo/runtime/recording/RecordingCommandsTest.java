package org.fuin.porelo.runtime.recording;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.NotATaskException;
import org.fuin.porelo.runtime.PinnedBinary;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.fuin.porelo.runtime.container.TaskCommandsContract;
import org.junit.jupiter.api.Test;

/** Runs the {@link TaskCommands} contract against the recording runtime, in memory. */
class RecordingCommandsTest extends TaskCommandsContract {

    /** The id the recording runtime holds for the task. */
    private static final String ID = "a1b2c3";

    /** A login container, which is no task. */
    private static final String LOGIN = "porelo-login-1700000000000";

    private final RecordingRuntime runtime = new RecordingRuntime();

    @Override
    protected TaskCommands given(final Map<String, Answer> answers) {
        final RecordingRuntime.Task task = new RecordingRuntime.Task(TASK, ID);
        task.running = true;
        answers.forEach(
                (word, answer) ->
                        task.answers.put(
                                word,
                                new RecordingRuntime.Reply(
                                        answer.exit(), answer.output(), answer.duration())));
        runtime.state().tasks.put(TASK, task);
        return runtime.commands();
    }

    @Override
    protected void meanwhile(final Meanwhile happens) {
        final RecordingRuntime.State state = runtime.state();
        final RecordingRuntime.Task task = state.tasks.get(TASK);
        task.meanwhile =
                () -> {
                    switch (happens) {
                        case REMOVED -> state.tasks.remove(TASK);
                        case STARTED_AGAIN -> {
                            runtime.containers().stop(TASK);
                            runtime.containers().start(TASK);
                        }
                        case SILENT -> {
                            state.refusing.put("ask", "no answer");
                            state.refusing.put("markOf", "no answer");
                        }
                    }
                };
    }

    @Override
    protected List<Ran> ran() {
        return runtime.state().tasks.values().stream()
                .flatMap(task -> task.runs.stream())
                .map(run -> new Ran(run.user(), run.command(), run.input(), run.detached()))
                .toList();
    }

    @Test
    void recordsEachCallByItsMethodAndTheContainerItNamed() {
        final TaskCommands commands = given(Map.of());

        commands.ask(TASK, Map.of(), List.of("echo", "marker"));
        commands.askAsRoot(TASK, List.of("echo", "marker"));
        commands.asRoot(TASK, List.of("echo", "marker"), null);
        commands.asRootDetached(TASK, List.of("echo", "marker"));
        commands.asUserDetached(TASK, "agent", List.of("echo", "marker"));
        commands.execute(
                TASK,
                Map.of(),
                List.of("echo", "marker"),
                directory.resolve("task.log"),
                Duration.ofSeconds(30),
                null);
        commands.pinnedBinary(TASK, "preview");
        assertThatThrownBy(() -> commands.ask(UNRECORDED, Map.of(), List.of("echo", "marker")))
                .isInstanceOf(NotATaskException.class);

        assertThat(runtime.state().asked)
                .containsExactly(
                        "ask " + TASK,
                        "askAsRoot " + TASK,
                        "asRoot " + TASK,
                        "asRootDetached " + TASK,
                        "asUserDetached " + TASK,
                        "execute " + TASK,
                        "pinnedBinary " + TASK,
                        "ask " + UNRECORDED);
    }

    @Test
    void aTaskIsFoundByItsIdAsWellAsByItsName() {
        given(Map.of()).ask(ID, Map.of("MARKER", "one"), List.of("echo", "marker"));

        assertThat(runtime.state().tasks.get(TASK).runs)
                .containsExactly(
                        new RecordingRuntime.Run(
                                "agent",
                                List.of("echo", "marker"),
                                Map.of("MARKER", "one"),
                                null,
                                false));
    }

    @Test
    void aPinCheckAnswersWhatTheTestSetForTheProgram() {
        final PinnedBinary.Answer pinned =
                new PinnedBinary.Pinned("preview", List.of("/usr/bin/preview"));
        final TaskCommands commands = given(Map.of());
        runtime.state().tasks.get(TASK).pinned.put("preview", pinned);

        assertThat(commands.pinnedBinary(TASK, "preview")).isEqualTo(pinned);
    }

    @Test
    void aPinCheckOfANameNoTaskHoldsIsUncheckedAndActsOnNothing() {
        assertThat(given(Map.of()).pinnedBinary(UNRECORDED, "preview"))
                .isEqualTo(new PinnedBinary.Unpinned(PinnedBinary.Reason.UNCHECKED, ""));
        assertThat(ran()).isEmpty();
    }

    @Test
    void aLoginContainerIsAskedAsPodmanPassesItsNameThrough() {
        final TaskCommands commands = given(Map.of());
        final RecordingRuntime.Task login = new RecordingRuntime.Task(LOGIN, "b0b0b0");
        runtime.state().logins.put(LOGIN, login);

        commands.askAsRoot(LOGIN, List.of("echo", "marker"));

        assertThat(login.runs)
                .containsExactly(
                        new RecordingRuntime.Run(
                                "root", List.of("echo", "marker"), Map.of(), null, false));
    }

    @Test
    void aTaskPoreloDidNotRecordIsActedOnByNothing() {
        final TaskCommands commands = given(Map.of());
        final RecordingRuntime.Task unrecorded = new RecordingRuntime.Task(UNRECORDED, "ffff00");
        unrecorded.recorded = false;
        runtime.state().tasks.put(UNRECORDED, unrecorded);

        assertThatThrownBy(() -> commands.ask(UNRECORDED, Map.of(), List.of("echo", "marker")))
                .isInstanceOf(NotATaskException.class);
        assertThat(commands.pinnedBinary(UNRECORDED, "preview"))
                .isEqualTo(new PinnedBinary.Unpinned(PinnedBinary.Reason.UNCHECKED, ""));
        assertThat(unrecorded.runs).isEmpty();
    }

    @Test
    void aContainerNoneHoldsIsRefusedAsAnUnknownContainer() {
        final TaskCommands commands = given(Map.of());

        assertThatThrownBy(() -> commands.ask("redis", Map.of(), List.of("echo", "marker")))
                .isExactlyInstanceOf(ContainerException.class)
                .hasMessageContaining("redis");
        assertThat(commands.pinnedBinary("redis", "preview"))
                .isEqualTo(new PinnedBinary.Unpinned(PinnedBinary.Reason.UNCHECKED, ""));
        assertThat(ran()).isEmpty();
    }
}
