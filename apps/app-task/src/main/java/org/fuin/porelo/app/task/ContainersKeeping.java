package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.wire.HelperPid;

/**
 * Ends the containers of a running task's builds once the server that made them was killed: it ends
 * them itself in any other case, and nobody else can reach them any more. Used by one thread.
 */
final class ContainersKeeping {

    private final PoreloContext context;

    private final Consumer<String> log;

    /** The process whose containers are gone, by task, so podman is not asked at every look. */
    private final Map<String, String> cleaned = new HashMap<>();

    private final Cleaning cleaning;

    /** Ends a task's containers. */
    interface Cleaning {

        /** What is left and why, or {@code null} when nothing is. */
        @org.jspecify.annotations.Nullable
        String clean(String container);
    }

    ContainersKeeping(final PoreloContext context, final Consumer<String> log) {
        this(context, log, container -> clean(context, container));
    }

    ContainersKeeping(
            final PoreloContext context, final Consumer<String> log, final Cleaning cleaning) {
        this.context = context;
        this.log = log;
        this.cleaning = cleaning;
    }

    private static @org.jspecify.annotations.Nullable String clean(
            final PoreloContext context, final String container) {
        final String left = ContainerService.clean(context, container);
        if (left != null) {
            return left;
        }
        // In the task, where they would hold a port for a container that is gone.
        try {
            new TaskForwards(
                            ContainerService.id(context, container),
                            0,
                            context.commands(),
                            context.limits(),
                            () -> 0)
                    .endAll();
            return null;
        } catch (final IOException ex) {
            return String.valueOf(ex.getMessage());
        }
    }

    /**
     * Looks at the running tasks.
     *
     * @param running The tasks.
     */
    void look(final Collection<String> running) {
        cleaned.keySet().retainAll(running);
        for (final String container : running) {
            try {
                look(container);
            } catch (final TaskReservations.ContainerNameTaken ex) {
                // Being stopped, removed or brought back, which clean up themselves.
            } catch (final IOException | RuntimeException ex) {
                failed(container, String.valueOf(ex.getMessage()), ex);
            }
        }
    }

    private void look(final String container) throws IOException {
        if (killed(container) == null) {
            return;
        }
        // While it is held no resume starts a server whose containers would be ended too.
        try (var reservation = new TaskReservations(context).resume(container).orElse(null)) {
            final String process = killed(container);
            if (process == null) {
                return;
            }
            final String left = cleaning.clean(container);
            if (left != null) {
                failed(container, left, null);
                return;
            }
            cleaned.put(container, process);
            log.accept(
                    container
                            + ": the server for its builds' containers was killed, and they were"
                            + " ended; builds get containers again once the task is stopped and"
                            + " started");
        }
    }

    /** What the server that was killed recorded, or {@code null} where none was or all is done. */
    private @org.jspecify.annotations.Nullable String killed(final String container)
            throws IOException {
        final Path pid =
                context.paths()
                        .tasks()
                        .containerState(container)
                        .resolve(ContainerService.HELPER + ".pid");
        if (!Files.isRegularFile(pid) || HelperPid.verified(pid).isPresent()) {
            return null;
        }
        final String process = Files.readString(pid);
        return process.equals(cleaned.get(container)) ? null : process;
    }

    private static void failed(
            final String container,
            final String why,
            final @org.jspecify.annotations.Nullable Exception ex) {
        ProgramLog.failed(
                "porelod: the containers of "
                        + container
                        + "'s builds were not ended, tried again each pass: "
                        + why,
                "the containers of a task's builds were not ended",
                ex == null ? new IOException(why) : ex);
    }
}
