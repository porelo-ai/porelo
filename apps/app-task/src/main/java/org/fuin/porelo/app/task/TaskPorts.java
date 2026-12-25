package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskLifecycle;

/**
 * The ports the account's tasks are recorded with. A stopped task holds none of its own, and its
 * firewall opens them again once it comes back, so they stay its own until it is removed. Programs
 * of one account may share a port, so nothing but the records says that another task has one.
 */
final class TaskPorts implements NetworkServices.OtherTasks {

    private final PoreloContext context;

    /**
     * Constructor.
     *
     * @param context The machine.
     */
    TaskPorts(final PoreloContext context) {
        this.context = context;
    }

    /** {@inheritDoc} */
    @Override
    public Path lock() {
        return context.paths().tasks().portsLock();
    }

    /** {@inheritDoc} */
    @Override
    public Set<Integer> recorded(final String container) throws IOException {
        final Set<Integer> ports = new HashSet<>();
        for (final Path root : List.of(running(), stopped())) {
            for (final Path state : others(root, container)) {
                ports.addAll(ports(state));
            }
        }
        return ports;
    }

    /**
     * Returns the ports of the account's other running tasks: those whose holder lives.
     *
     * @param container The task that asks.
     * @return Each port with its task's name.
     * @throws IOException When the tasks cannot be listed.
     */
    Map<Integer, String> ofRunning(final String container) throws IOException {
        final Map<Integer, String> ports = new HashMap<>();
        for (final Path state : others(running(), container)) {
            if (TaskLifecycle.alive(state.resolve(NetworkServices.KEEPER + ".pid"))) {
                ports(state).forEach(port -> ports.put(port, String.valueOf(state.getFileName())));
            }
        }
        return ports;
    }

    private Path running() {
        return context.paths().xdg().runtime();
    }

    /** Where a task's record is after a restart of the machine took its state. */
    private Path stopped() {
        return context.paths().tasks().taskRecords();
    }

    private static List<Path> others(final Path root, final String container) throws IOException {
        try (Stream<Path> listed = Files.list(root)) {
            return listed.filter(state -> !container.equals(String.valueOf(state.getFileName())))
                    .filter(state -> Files.isRegularFile(state.resolve(TaskHelpers.FILE)))
                    .toList();
        } catch (NoSuchFileException | NotDirectoryException ex) {
            // No task of the account was ever recorded there.
            return List.of();
        }
    }

    private static List<Integer> ports(final Path state) {
        return NetworkServices.keeper(TaskHelpers.readFrom(state).helpers())
                .map(NetworkServices.Keeper::ports)
                .orElse(List.of());
    }
}
