package org.fuin.porelo.app.account;

import java.io.IOException;
import java.util.List;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;

/** Runs a program on this process's terminal and waits for it. */
public final class TerminalPrograms {

    private TerminalPrograms() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Runs a command with this process's terminal and returns its exit code.
     *
     * <p>Waits rather than replacing this process. Replacing it left nothing behind to remove the
     * container afterwards, so every interactive task leaked one while promising the opposite.
     *
     * @param arguments Command and arguments.
     * @return Exit code, or 130 when interrupted.
     */
    public static int run(final List<String> arguments) {
        try {
            return waitFor(new ProcessBuilder(arguments).inheritIO().start());
        } catch (IOException ex) {
            throw new CommandException(Command.of(arguments), ex);
        }
    }

    /**
     * Waits until a terminal's child has exited, terminating it on interruption so it cannot keep
     * reading or writing after its caller restores the terminal.
     *
     * @param process The child with inherited terminal I/O.
     * @return Its exit code, or 130 when interrupted.
     */
    public static int waitFor(final Process process) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    final int code = process.waitFor();
                    return interrupted ? 130 : code;
                } catch (InterruptedException ex) {
                    interrupted = true;
                    process.destroyForcibly();
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
