package org.fuin.porelo.runtime.container;

import java.util.List;
import java.util.function.ToIntFunction;

/**
 * An attach to a task's session, run on the caller's own terminal as a child process it waits for.
 * The arguments stay inside: the caller runs it, never reads it.
 */
public final class Terminal {

    private final List<String> arguments;

    private Terminal(final List<String> arguments) {
        this.arguments = List.copyOf(arguments);
    }

    /**
     * Returns a terminal over a runtime's attach arguments; only a runtime makes one.
     *
     * @param arguments The program and its arguments.
     * @return The terminal.
     */
    public static Terminal of(final List<String> arguments) {
        return new Terminal(arguments);
    }

    /**
     * Runs the attach with inherited input and output and waits for it.
     *
     * @param exec Runs a program on the caller's terminal and returns its exit code.
     * @return The exit code.
     */
    public int run(final ToIntFunction<List<String>> exec) {
        return exec.applyAsInt(arguments);
    }

    @Override
    public String toString() {
        return "Terminal[" + arguments.getFirst() + "]";
    }
}
