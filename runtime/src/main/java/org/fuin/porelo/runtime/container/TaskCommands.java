package org.fuin.porelo.runtime.container;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.PinnedBinary;
import org.fuin.porelo.runtime.RunTimedOut;
import org.jspecify.annotations.Nullable;

/**
 * Runs commands in a task's container. Every call names the user it runs as; the caller gets a
 * result, never a list of arguments.
 */
public interface TaskCommands {

    /**
     * Runs a command as the agent and waits for it. A runtime refusal is kept in the result; a
     * runtime that cannot be run throws {@link org.fuin.porelo.core.process.CommandException}.
     *
     * @param container Container name.
     * @param environment Extra variables for this command only.
     * @param command Program and arguments.
     * @return What it printed and its exit code.
     */
    CommandResult ask(String container, Map<String, String> environment, List<String> command);

    /**
     * As {@link #ask}, started as an agent's run is: with the container's own variables, inside the
     * task's profile where one holds, and with no standard input. Waits no longer than the limit;
     * one that takes longer throws as a runtime that cannot be run does, and the command itself may
     * go on in the container.
     *
     * @param container Container name.
     * @param command Program and arguments.
     * @param limit How long to wait; more than nothing.
     * @return What it printed and its exit code.
     */
    CommandResult askAsRun(String container, List<String> command, Duration limit);

    /**
     * Starts a command as {@link #askAsRun} does and joins it to its caller: what is written to the
     * process reaches the command's standard input, and its output is the process's. Closing the
     * input ends it for the command too.
     *
     * @param container Container name.
     * @param command Program and arguments.
     * @return The running client of the command, its error output the caller's own.
     * @throws java.io.IOException If the runtime cannot be started.
     */
    default Process relay(final String container, final List<String> command)
            throws java.io.IOException {
        return relay(container, command, ProcessBuilder.Redirect.INHERIT);
    }

    /**
     * As {@link #relay(String, List)}, with its error output sent elsewhere: what the command
     * writes there is the task's word, which a caller may not want at the person's terminal.
     *
     * @param container Container name or id.
     * @param command Program and arguments.
     * @param errors Where the error output goes.
     * @return The running client of the command.
     * @throws java.io.IOException If the runtime cannot be started.
     */
    Process relay(String container, List<String> command, ProcessBuilder.Redirect errors)
            throws java.io.IOException;

    /**
     * Runs a command as the container's root and waits for it, its output discarded. A runtime
     * refusal answers its exit code; a runtime that cannot be run throws {@link
     * org.fuin.porelo.runtime.ContainerException}.
     *
     * @param container Container name.
     * @param command Program and arguments.
     * @param input File whose bytes go to its standard input, or {@code null} for none.
     * @return Its exit code.
     */
    int asRoot(String container, List<String> command, @Nullable Path input);

    /**
     * Runs a command as the container's root and waits for it, its output kept. A runtime refusal
     * is kept in the result; a runtime that cannot be run throws {@link
     * org.fuin.porelo.core.process.CommandException}.
     *
     * @param container Container name.
     * @param command Program and arguments.
     * @return What it printed and its exit code.
     */
    CommandResult askAsRoot(String container, List<String> command);

    /**
     * As {@link #askAsRoot(String, List)}, waiting no longer than the limit. One that takes longer
     * throws as a runtime that cannot be run does; the command itself may go on in the container.
     *
     * @param container Container name.
     * @param command Program and arguments.
     * @param limit How long to wait; more than nothing.
     * @return What it printed and its exit code.
     */
    CommandResult askAsRoot(String container, List<String> command, Duration limit);

    /**
     * Starts a command as the container's root and does not wait for it. A runtime refusal answers
     * its exit code; a runtime that cannot be run throws {@link
     * org.fuin.porelo.runtime.ContainerException}.
     *
     * @param container Container name.
     * @param command Program and arguments.
     * @return The exit code of the start itself.
     */
    int asRootDetached(String container, List<String> command);

    /**
     * As {@link #asRootDetached(String, List)}, waiting for the start itself no longer than the
     * limit.
     *
     * @param container Container name.
     * @param command Program and arguments.
     * @param limit How long to wait; more than nothing.
     * @return The exit code of the start itself.
     * @throws RunTimedOut If the start outlasts the limit.
     */
    int asRootDetached(String container, List<String> command, Duration limit);

    /**
     * Runs an unattended command as the agent, its output written to a file. A runtime that cannot
     * be run throws {@link org.fuin.porelo.runtime.ContainerException}; how the command ended, that
     * its whole task is gone, or that neither can be said is the outcome, never a number alone.
     *
     * <p>At the time limit only the client is ended; the command goes on in the container until the
     * caller stops it.
     *
     * @param container Container name.
     * @param environment Extra variables for this command only.
     * @param command Program and arguments.
     * @param output File to write standard output and error into.
     * @param timeout How long the command may run.
     * @param client What a run's client leaves for whoever settles the run, or {@code null}.
     * @return What became of the command.
     * @throws RunTimedOut If the command outlasts the limit.
     */
    CommandOutcome execute(
            String container,
            Map<String, String> environment,
            List<String> command,
            Path output,
            Duration timeout,
            @Nullable RunClient client);

    /**
     * Asks whether a program in the container is the one Porelo pinned. A runtime that cannot be
     * asked answers {@link PinnedBinary.Unpinned} with reason {@link
     * PinnedBinary.Reason#UNCHECKED}.
     *
     * @param container Container name.
     * @param name The program's name.
     * @return The answer.
     */
    PinnedBinary.Answer pinnedBinary(String container, String name);
}
