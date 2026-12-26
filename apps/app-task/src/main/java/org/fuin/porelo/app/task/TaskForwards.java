package org.fuin.porelo.app.task;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.function.IntSupplier;
import org.fuin.porelo.containers.Forwards;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.Containerfile;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.fuin.porelo.wire.LimitFactors;

/**
 * Opens the ports of a task that stand for ports of its containers: a listener in the task for
 * each, run by the task's root, so the agent's user cannot end one.
 */
final class TaskForwards implements Forwards {

    /** What the script ends with when another program has the port. */
    static final int TAKEN = 4;

    /** The range a free port is looked for in, which programs take their own from as well. */
    static final int FIRST = 32768;

    /** The first port after that range. */
    static final int END = 61000;

    /** How many ports are tried before a task counts as having none free. */
    private static final int TRIES = 20;

    private static final Duration LIMIT = Duration.ofSeconds(20);

    /**
     * Whether a port listens at any address, read from the kernel's tables: state {@code 0A} in the
     * fourth field.
     */
    private static final String LISTENS =
            "listens() { cat /proc/net/tcp /proc/net/tcp6 2>/dev/null"
                    + " | while read -r a b c d e; do case \"$b $d\" in *\":$1 0A\") echo y;; esac;"
                    + " done | grep -q y; }";

    private final String task;

    private final int hostPort;

    private final TaskCommands commands;

    private final LimitFactors limits;

    private final IntSupplier free;

    /**
     * Constructor.
     *
     * @param task The full id of the task's own container, so no later task of its name is meant.
     * @param hostPort The container server's port on this host.
     * @param commands Runs commands in the task.
     * @param limits The machine's factors.
     * @param free Names a port to try, from {@link #FIRST} to below {@link #END}.
     */
    TaskForwards(
            final String task,
            final int hostPort,
            final TaskCommands commands,
            final LimitFactors limits,
            final IntSupplier free) {
        this.task = task;
        this.hostPort = hostPort;
        this.commands = commands;
        this.limits = limits;
        this.free = free;
    }

    @Override
    public int open(final String container, final int port, final int wanted) throws IOException {
        if (wanted > 0) {
            if (!opened(container, port, wanted)) {
                throw new IOException("the task's port " + wanted + " is taken");
            }
            return wanted;
        }
        for (int i = 0; i < TRIES; i++) {
            final int tried = free.getAsInt();
            if (opened(container, port, tried)) {
                return tried;
            }
        }
        throw new IOException("the task has no free port: " + TRIES + " were tried");
    }

    @Override
    public void end(final String container) {
        if (!container.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("a container is named by its full id");
        }
        // What carries a connection now names the container in its command line too, and ends with
        // it.
        try {
            run(ending(container + "*"));
        } catch (IOException ex) {
            // A task that has ended has no listener left, and one that has not loses the port with
            // it: what still connects there is refused by the server.
        }
    }

    /**
     * Ends the listeners of every container, and keeps the one for the build's own calls: for a
     * server that was killed and can end none itself.
     *
     * @throws IOException When the task cannot be asked.
     */
    void endAll() throws IOException {
        // A container's listener ends with its id; two digits tell it from the calls' own word.
        final CommandResult result = run(ending("\" #\"[0-9a-f][0-9a-f]*"));
        if (result.exitCode() != 0) {
            throw new IOException("the task's ports could not be ended: exit " + result.exitCode());
        }
    }

    /**
     * Ends each of root's socats whose command line holds the pattern. Told by the program it is,
     * so this script, which holds the pattern as well, does not end.
     */
    private static String ending(final String pattern) {
        return "for d in /proc/[0-9]*; do [ -O \"$d\" ] || continue;"
                + " case \"$(tr '\\0' ' ' < \"$d/cmdline\" 2>/dev/null)\" in \""
                + Containerfile.SOCAT
                + " \"*"
                + pattern
                + ") kill \"${d#/proc/}\" 2>/dev/null;; esac; done; exit 0";
    }

    /** One at a time: of two at once, one could take the other's listener for its own. */
    private synchronized boolean opened(final String container, final int port, final int from)
            throws IOException {
        final CommandResult result = run(script(container, port, from));
        if (result.exitCode() == TAKEN) {
            return false;
        }
        if (result.exitCode() != 0) {
            throw new IOException(
                    "the task's port "
                            + from
                            + " could not be opened: exit "
                            + result.exitCode()
                            + " "
                            + result.standardError().strip());
        }
        return true;
    }

    private String script(final String container, final int port, final int from) {
        return LISTENS
                + String.format("; h=%04X; listens $h && exit %d; ", from, TAKEN)
                + ContainerWay.listener(from, container, port, hostPort, limits)
                + " </dev/null >/dev/null 2>&1 & p=$!; while kill -0 $p 2>/dev/null; do"
                + " listens $h && exit 0; sleep 0.05; done; exit "
                + TAKEN;
    }

    private CommandResult run(final String script) throws IOException {
        try {
            return commands.askAsRoot(
                    task,
                    List.of("/usr/bin/env", "-i", "PATH=/usr/bin:/bin", "/bin/sh", "-c", script),
                    limits.machines(LIMIT));
        } catch (ContainerException | CommandException ex) {
            throw new IOException("the task could not be asked: " + ex.getMessage(), ex);
        }
    }
}
