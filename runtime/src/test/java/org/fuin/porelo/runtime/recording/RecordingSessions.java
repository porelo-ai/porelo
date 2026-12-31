package org.fuin.porelo.runtime.recording;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.runtime.Containerfile;
import org.fuin.porelo.runtime.container.AgentExit;
import org.fuin.porelo.runtime.container.Screen;
import org.fuin.porelo.runtime.container.SessionState;
import org.fuin.porelo.runtime.container.TaskSessions;
import org.fuin.porelo.runtime.container.Terminal;
import org.jspecify.annotations.Nullable;

/**
 * TaskSessions in memory: what a test asks is recorded in the runtime's state, and nothing runs. A
 * task's session lives where {@link RecordingRuntime.Task#session} says so, shows its {@link
 * RecordingRuntime.Task#screen} and keeps what is typed in {@link RecordingRuntime.Task#received}.
 * A name the state holds no record of is answered as Podman answers it: nothing reaches a session,
 * and no terminal is given.
 *
 * <p>A terminal holds no process here: it is handed to the caller's exec with the words {@code
 * open} or {@code attach}, the task's name, each variable asked for, then what the session runs.
 * Running it changes nothing in the state, since nothing could be attached to.
 */
public final class RecordingSessions implements TaskSessions {

    /** A color's escape, as tmux keeps it with its escapes. */
    private static final String ESCAPE = "\u001b\\[[0-9;]*m";

    /** The most lines a session keeps, as the task's image sets it. */
    private static final int KEPT = Integer.parseInt(Containerfile.SCROLLBACK);

    private final RecordingRuntime.State state;

    RecordingSessions(final RecordingRuntime.State state) {
        this.state = state;
    }

    @Override
    public Terminal open(
            final String container, final @Nullable String script, final List<String> environment) {
        state.ask("open " + container);
        return terminal(
                "open", container, environment, script == null ? List.of() : List.of(script));
    }

    @Override
    public SessionState state(final String container) {
        state.ask("state " + container);
        return stateOf(container);
    }

    @Override
    public boolean ended(final String container) {
        state.ask("ended " + container);
        return HeldTasks.find(state, container).map(task -> task.returned).orElse(false)
                && stateOf(container) == SessionState.GONE;
    }

    @Override
    public @Nullable AgentExit agentExit(final String container) {
        state.ask("agentExit " + container);
        state.during.getOrDefault("agentExit", () -> {}).run();
        return HeldTasks.find(state, container)
                .filter(task -> task.running)
                .map(task -> task.exit)
                .orElse(null);
    }

    @Override
    public Screen screen(final String container, final int last, final boolean escapes) {
        state.ask("screen " + container);
        final Optional<RecordingRuntime.Task> task = live(container);
        if (task.isEmpty()) {
            return new Screen(List.of(), false);
        }
        final int lines = Math.max(1, Math.min(last, KEPT));
        final List<String> shown = new ArrayList<>();
        for (final String line : task.get().screen) {
            shown.add(escapes ? line : line.replaceAll(ESCAPE, ""));
        }
        while (!shown.isEmpty() && shown.getLast().replaceAll(ESCAPE, "").isBlank()) {
            shown.removeLast();
        }
        return new Screen(
                List.copyOf(shown.subList(Math.max(0, shown.size() - lines), shown.size())), true);
    }

    @Override
    public @Nullable String shown(final String container) {
        state.ask("shown " + container);
        return live(container)
                .map(
                        task ->
                                task.screen.stream()
                                        .map(line -> line.replaceAll(ESCAPE, "") + "\n")
                                        .reduce("", String::concat))
                .orElse(null);
    }

    @Override
    public boolean type(final String container, final String line) {
        state.ask("type " + container);
        final Optional<RecordingRuntime.Task> task = live(container);
        task.ifPresent(
                held -> {
                    held.received.add(line);
                    held.received.add("Enter");
                });
        return task.isPresent();
    }

    @Override
    public boolean enter(final String container) {
        state.ask("enter " + container);
        final Optional<RecordingRuntime.Task> task = live(container);
        task.ifPresent(held -> held.received.add("Enter"));
        return task.isPresent();
    }

    @Override
    public Terminal attach(
            final String container,
            final String shell,
            final @Nullable String command,
            final @Nullable String label,
            final List<String> environment) {
        state.ask("attach " + container);
        final List<String> runs = new ArrayList<>(List.of(shell));
        if (command != null) {
            runs.add(command);
        }
        if (label != null) {
            runs.add(label);
        }
        return terminal("attach", container, environment, runs);
    }

    @Override
    public Terminal attach(
            final String container, final List<String> command, final List<String> environment) {
        state.ask("attach " + container);
        return terminal("attach", container, environment, command);
    }

    /**
     * Starts the session of a task the state holds, which then lives; one it holds no record of is
     * answered as podman answers a container it does not know.
     */
    @Override
    public int start(
            final String container,
            final String shell,
            final @Nullable String command,
            final @Nullable String label) {
        state.ask("start " + container + (command == null ? "" : " " + command));
        final Optional<RecordingRuntime.Task> task = HeldTasks.find(state, container);
        task.ifPresent(held -> held.session = true);
        return task.isPresent() ? 0 : 125;
    }

    /** What the session's state is, without recording a call. */
    private SessionState stateOf(final String container) {
        return HeldTasks.find(state, container)
                .map(
                        task -> {
                            if (task.unanswered) {
                                return SessionState.UNKNOWN;
                            }
                            return task.session ? SessionState.ALIVE : SessionState.GONE;
                        })
                .orElse(SessionState.UNKNOWN);
    }

    /** The task, where its session lives. */
    private Optional<RecordingRuntime.Task> live(final String container) {
        return HeldTasks.find(state, container).filter(task -> !task.unanswered && task.session);
    }

    private Terminal terminal(
            final String verb,
            final String container,
            final List<String> environment,
            final List<String> runs) {
        final RecordingRuntime.Task task = HeldTasks.of(state, container);
        final List<String> arguments = new ArrayList<>(List.of(verb, task.name));
        arguments.addAll(environment);
        arguments.addAll(runs);
        return Terminal.of(arguments);
    }
}
