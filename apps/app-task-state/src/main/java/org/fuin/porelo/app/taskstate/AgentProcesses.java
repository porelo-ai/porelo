package org.fuin.porelo.app.taskstate;

import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.base.PoreloContext;
import org.jspecify.annotations.Nullable;

/** Reads whether a process of a task's agent runs in its container. */
public final class AgentProcesses {

    private AgentProcesses() {}

    /**
     * Says whether a process of the agent's binary is in the container, started by a run or by a
     * person in the session alike.
     *
     * @param context The machine.
     * @param agents Where the installed agents come from.
     * @param container The task's container.
     * @param agent The task's agent.
     * @return Whether one is, or empty when the container's processes or the agent's binary cannot
     *     be read.
     */
    public static Optional<Boolean> runs(
            final PoreloContext context,
            final Supplier<InstalledAgents> agents,
            final String container,
            final String agent) {
        final String binary = binaryOf(agents, agent);
        return binary == null ? Optional.empty() : runs(context, container, binary);
    }

    /**
     * Says whether a process of a binary is in the container, for a caller that asks often and
     * keeps the binary's name.
     *
     * @param context The machine.
     * @param container The task's container.
     * @param binary The binary's bare name.
     * @return Whether one is, or empty when the container's processes cannot be read.
     */
    public static Optional<Boolean> runs(
            final PoreloContext context, final String container, final String binary) {
        return context.processes()
                .flatMap(told -> told.processes(container))
                .map(found -> found.stream().anyMatch(words -> runsBinary(words, binary)));
    }

    /**
     * Returns the bare name of an installed agent's binary.
     *
     * @param agents Where the installed agents come from.
     * @param agent The agent.
     * @return The name, or {@code null} when none is read.
     */
    public static @Nullable String binaryOf(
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
                .map(AgentProcesses::baseName)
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
