package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.wire.TaskProfile;
import org.jspecify.annotations.Nullable;

/**
 * Reads whether the agent of a task whose container is up has ended its run, and whether its agent
 * may still run in it.
 */
public final class RunEndedReading {

    private RunEndedReading() {}

    /**
     * Says whether the agent of a task whose container is up has ended its run: nothing of it is
     * still live, and its log or its recorded end says so, read at once.
     *
     * <p>The log alone let a second agent start beside a live one: an end at the time limit is
     * recorded before the stop that may fail, a log can read as ended while its waiter still waits,
     * and a person's agent in the task's session writes no log at all. So a run counts as ended
     * only when nothing waits on it and no agent runs in the container; what cannot be read counts
     * as running, and the start then refuses.
     */
    static boolean onMachine(
            final PoreloContext context, final BringBackPorts ports, final String container) {
        return ended(context, ports.keptProfile(container), ports.installedAgents(), container);
    }

    /**
     * Says whether the agent of a task whose container is up works, so that a second start of it is
     * refused: by the reading that start itself takes, which counts what it cannot read as working.
     *
     * @param context The machine.
     * @param container The task's container, which is up.
     * @return Whether it does.
     */
    public static boolean works(final PoreloContext context, final String container) {
        final TaskProfile live =
                TaskProfile.readFrom(context.paths().tasks().containerState(container));
        // As the start reads it: after a reboot the runtime directory's record is not back yet.
        final TaskProfile profile =
                live != null
                        ? live
                        : TaskProfile.readFrom(context.paths().tasks().taskRecord(container));
        return !ended(context, profile, context::agents, container);
    }

    private static boolean ended(
            final PoreloContext context,
            final @Nullable TaskProfile profile,
            final Supplier<InstalledAgents> agents,
            final String container) {
        if (profile == null || profile.agent() == null) {
            return false;
        }
        final Path state = context.paths().tasks().containerState(container);
        if (RunLimit.mayBeWaitedOn(state, RunLimit.Waiter::alive)
                || agentMayRunIn(context, agents, container, profile.agent())) {
            return false;
        }
        // Only now: with its waiter and its agent gone nothing writes the log any more.
        return AgentEnding.over(context, container).about(container, true, profile.agent(), state)
                != null;
    }

    /**
     * Says whether the task's agent may run in its container: a process of its binary is there,
     * started by a run or by a person in the session alike, or the container's processes or the
     * agent's binary cannot be read, the runtime telling no process of its tasks among them.
     *
     * @param context The machine.
     * @param agents Where the installed agents come from.
     * @param container The task's container.
     * @param agent The task's agent.
     * @return {@code true} when it may.
     */
    static boolean agentMayRunIn(
            final PoreloContext context,
            final Supplier<InstalledAgents> agents,
            final String container,
            final String agent) {
        final String binary = agentBinaryName(agents, agent);
        if (binary == null) {
            return true;
        }
        // A runtime that tells no process of its tasks reads as one that did not say: the agent may
        // still run.
        final Optional<java.util.List<java.util.List<String>>> processes =
                context.processes().flatMap(told -> told.processes(container));
        return processes.isEmpty()
                || processes.get().stream().anyMatch(words -> runsBinary(words, binary));
    }

    /** Returns the bare name of an installed agent's binary, or {@code null} when none is read. */
    private static @Nullable String agentBinaryName(
            final Supplier<InstalledAgents> agents, final String agent) {
        try (InstalledAgents installed = agents.get()) {
            return installed.find(agent).map(found -> found.definition().binary()).orElse(null);
        } catch (RuntimeException ex) {
            // An agent that cannot be asked has no binary to tell its process by.
            return null;
        }
    }

    /**
     * Says whether a process runs a binary: by any of its words, which may be the binary's path
     * after an interpreter and its options, a script named after it, or the title the program gave
     * itself. A tmux process is not the agent, though its command line may name the agent it
     * started.
     */
    private static boolean runsBinary(final java.util.List<String> words, final String binary) {
        if (words.isEmpty() || baseName(words.get(0)).equals("tmux")) {
            return false;
        }
        return words.stream()
                .map(RunEndedReading::baseName)
                .anyMatch(
                        name ->
                                name.equals(binary)
                                        || name.equals(binary + ".js")
                                        || name.equals(binary + ".mjs")
                                        || name.equals(binary + ".cjs"));
    }

    private static String baseName(final String word) {
        return word.substring(word.lastIndexOf('/') + 1);
    }
}
