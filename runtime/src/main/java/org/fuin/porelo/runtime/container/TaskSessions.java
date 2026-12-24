package org.fuin.porelo.runtime.container;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The agent's session in a task: opened, read and typed into by Porelo as the container's root,
 * attached to by the person.
 */
public interface TaskSessions {

    /**
     * Returns the start of the session as the container's root, which joins it where it lives. A
     * runtime that cannot be asked still yields a terminal command; it fails when run.
     *
     * @param container Container name.
     * @param script What the session's first window runs, or {@code null} for the shell alone.
     * @param environment Extra variables, each {@code NAME=value}; never a secret, as the value
     *     stands on the runtime's command line, where any process of the account can read it.
     * @return The terminal to run.
     */
    Terminal open(String container, @Nullable String script, List<String> environment);

    /**
     * Asks Porelo's tmux server about the session. A runtime that cannot be asked answers {@link
     * SessionState#UNKNOWN}.
     *
     * @param container Container name.
     * @return What it says.
     */
    SessionState state(String container);

    /**
     * Tells whether the session has ended. A runtime that cannot be asked answers {@code false}.
     *
     * @param container Container name.
     * @return {@code true} once it has.
     */
    boolean ended(String container);

    /**
     * Reads how the agent the session was started with ended, as the session's window wrote it. A
     * runtime that cannot be asked answers {@code null}.
     *
     * @param container Container name.
     * @return How it ended, or {@code null} while it goes on, or when that cannot be read.
     */
    @Nullable AgentExit agentExit(String container);

    /**
     * Reads what the session's terminal shows, without attaching. A runtime that cannot be asked
     * answers an empty screen with {@link Screen#live()} false.
     *
     * @param container Container name.
     * @param last How many lines.
     * @param escapes Whether the colors' escapes are kept.
     * @return The screen.
     */
    Screen screen(String container, int last, boolean escapes);

    /**
     * Reads what the session's window shows now, its visible part only, as tmux joins its wrapped
     * lines: for a caller that reads the whole drawn screen, blank lines and all. A runtime that
     * cannot be asked answers {@code null}.
     *
     * @param container Container name.
     * @return What it shows, or {@code null} where no session answers or it could not be asked.
     */
    @Nullable String shown(String container);

    /**
     * Types a line into the session, then presses enter. A runtime that cannot be asked answers
     * {@code false}.
     *
     * @param container Container name.
     * @param line The text.
     * @return {@code true} if both arrived.
     */
    boolean type(String container, String line);

    /**
     * Presses enter in the session. A runtime that cannot be asked answers {@code false}.
     *
     * @param container Container name.
     * @return {@code true} if it arrived.
     */
    boolean enter(String container);

    /**
     * Returns the attach of the person's terminal to the session as the agent: where the session is
     * gone, it is made anew with a window that runs the command first, then leaves the shell. A
     * runtime that cannot be asked still yields a terminal command; it fails when run.
     *
     * @param container Container name.
     * @param shell The shell the session runs.
     * @param command What its window runs, or {@code null} for the shell.
     * @param label The window's label, or {@code null}.
     * @param environment Extra variables, each {@code NAME=value}; never a secret, as the value
     *     stands on the runtime's command line, where any process of the account can read it.
     * @return The terminal to run.
     */
    Terminal attach(
            String container,
            String shell,
            @Nullable String command,
            @Nullable String label,
            List<String> environment);

    /**
     * Returns the attach of the person's terminal to a command run in the container as the agent. A
     * runtime that cannot be asked still yields a terminal command; it fails when run.
     *
     * @param container Container name.
     * @param command Program and arguments.
     * @param environment Extra variables, each {@code NAME=value}; never a secret, as the value
     *     stands on the runtime's command line, where any process of the account can read it.
     * @return The terminal to run.
     */
    Terminal attach(String container, List<String> command, List<String> environment);

    /**
     * Starts the session as {@link #attach(String, String, String, String, List)} makes it anew,
     * with no terminal attached: the window runs the command first, then leaves the shell, and the
     * session stays up for a later attach.
     *
     * @param container Container name.
     * @param shell The shell the session runs.
     * @param command What its window runs, or {@code null} for the shell.
     * @param label The window's label, or {@code null}.
     * @return The runtime's exit code: 0 once the session stands, any other a refusal.
     */
    int start(String container, String shell, @Nullable String command, @Nullable String label);
}
