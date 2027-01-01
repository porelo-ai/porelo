package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BooleanSupplier;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.Containerfile;
import org.fuin.porelo.supervisor.PortRelay;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.LimitFactors;

/**
 * The far side of a forward into a task whose loopback this machine cannot enter: one program of
 * the task's for each connection, whose standard input and output carry the bytes.
 *
 * <p>It is started as the agent's user, listens nowhere, and connects to the one port it was told.
 * None outlives the forward: a close waits for a start under way and ends what it started too.
 */
final class PortPrograms implements PortRelay.FarSide, AutoCloseable {

    /** How long one side of a connection may go on once the other sent its last, as the proxy. */
    private static final Duration HALF = Duration.ofMinutes(10);

    /**
     * Connects to the port on the task's loopback, 127.0.0.1 first and ::1 where only that one
     * listens: told from the kernel's tables (state {@code 0A} listens), since a connection made to
     * try an address would reach the server as one more client, and a second try after a failure
     * could send a server the rest of a request.
     *
     * <p>The server's end closes the output, and that ends the program; socat alone would wait for
     * the client's end first, and a client that reads an answer to its end waits for that one. The
     * client's end is passed on, and the answer still read for as long as the wait says.
     */
    private static final String CARRY =
            """
            port=$(printf %%04X "$1")
            listens() {
                while read -r n at peer state rest; do
                    case "$at $state" in "$2:$port 0A" | "$3:$port 0A") return 0 ;; esac
                done < "$1"
                return 1
            }
            server="TCP4:127.0.0.1:$1"
            if ! listens /proc/net/tcp 0100007F 00000000 &&
                listens /proc/net/tcp6 00000000000000000000000001000000 00000000000000000000000000000000
            then
                server="TCP6:[::1]:$1"
            fi
            %1$s -t %2$d 'STDIN!!STDOUT,shut-close' "$server" | { %1$s -u STDIN STDOUT; kill $$; }
            """;

    /**
     * Ends what carried a connection to the port and was left, and says whether the program that
     * carries one is there. The agent's user could run the same command, and only its own are
     * ended.
     */
    private static final String CLEAR =
            """
            for d in /proc/[0-9]*; do
                case "$(/usr/bin/tr '\\0' ' ' 2>/dev/null < "$d/cmdline")" in
                "%1$s -t "*" STDIN!!STDOUT,shut-close TCP4:127.0.0.1:$1 " | \\
                "%1$s -t "*" STDIN!!STDOUT,shut-close TCP6:[::1]:$1 ") kill "${d#/proc/}" 2>/dev/null ;;
                esac
            done
            [ -x %1$s ]
            """;

    /** Starts the program of one connection. */
    @FunctionalInterface
    interface Start {

        /**
         * Starts it.
         *
         * @return Its client on this machine.
         * @throws IOException If it cannot be started.
         */
        Process start() throws IOException;
    }

    private final Start start;

    private final BooleanSupplier reachable;

    private final LimitFactors limits;

    /** Held shared by each start and alone by the close, so none is under way once it closed. */
    private final ReentrantReadWriteLock starts = new ReentrantReadWriteLock();

    private final Set<Process> running = ConcurrentHashMap.newKeySet();

    private boolean closed;

    /**
     * Constructor.
     *
     * @param start Starts the program of one connection.
     * @param reachable Whether the run of the task the forward was opened for goes on, asked before
     *     each start.
     * @param limits The factors the end of a program follows.
     */
    PortPrograms(final Start start, final BooleanSupplier reachable, final LimitFactors limits) {
        this.start = start;
        this.reachable = reachable;
        this.limits = limits;
    }

    /**
     * Returns the program that carries one connection to a port of the task.
     *
     * @param port The port, the only value in it that a forward chooses.
     * @param limits The factors its wait follows.
     * @return Program and arguments.
     */
    static List<String> carrying(final int port, final LimitFactors limits) {
        return List.of(
                "/bin/sh",
                "-c",
                CARRY.formatted(Containerfile.SOCAT, limits.services(HALF).toSeconds()),
                "sh",
                String.valueOf(port));
    }

    /**
     * Returns the command that ends what a forward of a port left in the task, and answers 0 where
     * the program that carries a connection is there.
     *
     * @param port The port.
     * @return Program and arguments.
     */
    static List<String> clearing(final int port) {
        return List.of(
                "/bin/sh", "-c", CLEAR.formatted(Containerfile.SOCAT), "sh", String.valueOf(port));
    }

    @Override
    public PortRelay.FarEnd open() throws IOException {
        starts.readLock().lock();
        try {
            if (closed || !reachable.getAsBoolean()) {
                throw new IOException("the forward or the task has ended");
            }
            final Process program = start.start();
            running.add(program);
            return new ProgramEnd(program);
        } catch (ContainerException | CommandException ex) {
            throw new IOException("the program in the task was not started", ex);
        } finally {
            starts.readLock().unlock();
        }
    }

    /** Ends every program, one whose start is under way included, and starts no further one. */
    @Override
    public void close() {
        starts.writeLock().lock();
        try {
            closed = true;
        } finally {
            starts.writeLock().unlock();
        }
        HelperPid.endAll(
                running.stream().map(Process::toHandle).toList(),
                limits.machines(HelperPid.GRACE),
                limits);
    }

    /** The far end of one connection: the program's input and output. */
    private final class ProgramEnd implements PortRelay.FarEnd {

        private final Process program;

        private final InputStream from;

        private final OutputStream to;

        private ProgramEnd(final Process program) {
            this.program = program;
            this.from = program.getInputStream();
            this.to = program.getOutputStream();
        }

        @Override
        public int read(final ByteBuffer into) throws IOException {
            final byte[] bytes = new byte[into.remaining()];
            final int read = from.read(bytes);
            if (read > 0) {
                into.put(bytes, 0, read);
            }
            return read;
        }

        @Override
        public int write(final ByteBuffer bytes) throws IOException {
            final byte[] sent = new byte[bytes.remaining()];
            bytes.get(sent);
            to.write(sent);
            to.flush();
            return sent.length;
        }

        @Override
        public void shutdownOutput() throws IOException {
            to.close();
        }

        @Override
        public boolean goneOnceSilent() {
            return true;
        }

        @Override
        public boolean isOpen() {
            return program.isAlive();
        }

        @Override
        public void close() throws IOException {
            if (HelperPid.end(program.toHandle(), limits.machines(HelperPid.GRACE), limits)) {
                running.remove(program);
                from.close();
                to.close();
            }
        }
    }
}
