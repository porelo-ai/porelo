package org.fuin.porelo.runtime.container;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The agent's session in a task: opened, read and typed into by Porelo as the container's root,
 * attached to by the person.
 */
public interface TaskSessions {

    /**
     * Returns the start of the session as the container's root, which joins it where it lives.
     *
     * @param container Container name.
     * @param script What the session's first window runs, or {@code null} for the shell alone.
     * @param environment Extra variables, each {@code NAME=value}.
     * @return The terminal to run.
     */
    Terminal open(String container, @Nullable String script, List<String> environment);

    /**
     * Asks Porelo's tmux server about the session.
     *
     * @param container Container name.
     * @return What it says.
     */
    SessionState state(String container);

    /**
     * Tells whether the session has ended.
     *
     * @param container Container name.
     * @return {@code true} once it has.
     */
    boolean ended(String container);

    /**
     * Reads what the session's terminal shows, without attaching.
     *
     * @param container Container name.
     * @param last How many lines.
     * @param escapes Whether the colors' escapes are kept.
     * @return The screen.
     */
    Screen screen(String container, int last, boolean escapes);

    /**
     * Types a line into the session, without pressing enter.
     *
     * @param container Container name.
     * @param line The text.
     * @return {@code true} if it arrived.
     */
    boolean type(String container, String line);

    /**
     * Presses enter in the session.
     *
     * @param container Container name.
     * @return {@code true} if it arrived.
     */
    boolean enter(String container);

    /**
     * Returns the attach of the person's terminal to the session as the agent.
     *
     * @param container Container name.
     * @param shell The shell the session runs.
     * @param command What its window runs, or {@code null} for the shell.
     * @param label The window's label, or {@code null}.
     * @param environment Extra variables, each {@code NAME=value}.
     * @return The terminal to run.
     */
    Terminal attach(
            String container,
            String shell,
            @Nullable String command,
            @Nullable String label,
            List<String> environment);

    /**
     * Returns the attach of the person's terminal to a command run in the container as the agent.
     *
     * @param container Container name.
     * @param command Program and arguments.
     * @param environment Extra variables, each {@code NAME=value}.
     * @return The terminal to run.
     */
    Terminal attach(String container, List<String> command, List<String> environment);
}
