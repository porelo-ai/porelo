package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.process.HelperScope;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.supervisor.HeldPorts;
import org.fuin.porelo.wire.HelperPid;
import org.jspecify.annotations.Nullable;

/**
 * Keeps the ports of every running task held while porelod runs: it holds them itself beside the
 * task's own helper, and starts that helper again where it ended. A task whose ports cannot be had
 * back is stopped, since its firewall lets it go on talking to whatever has them now. Used by one
 * thread.
 */
final class PortKeeping implements AutoCloseable {

    private final PoreloContext context;

    private final Consumer<String> log;

    private final Map<String, HeldPorts> held = new HashMap<>();

    PortKeeping(final PoreloContext context, final Consumer<String> log) {
        this.context = context;
        this.log = log;
    }

    /**
     * Lets go of the ports of tasks that do not run.
     *
     * @param running The tasks that do.
     */
    void only(final Collection<String> running) {
        held.entrySet()
                .removeIf(
                        each -> {
                            if (running.contains(each.getKey())) {
                                return false;
                            }
                            each.getValue().close();
                            return true;
                        });
    }

    /**
     * Looks at the running tasks: takes the ports of all of them first, so that one whose helper is
     * slow to come back leaves no other's ports to anybody.
     *
     * @param running The tasks.
     */
    void look(final Collection<String> running) {
        final Map<String, Looked> looked = new LinkedHashMap<>();
        for (final String container : running) {
            guarded(container, () -> looked.put(container, taken(container)));
        }
        looked.forEach((container, found) -> guarded(container, () -> settle(container, found)));
    }

    /**
     * What a look found.
     *
     * @param keeper What its record says is held for it, or {@code null} when it says nothing.
     * @param missing The ports another program has.
     */
    private record Looked(NetworkServices.@Nullable Keeper keeper, List<String> missing) {}

    /** One step for one task; what goes wrong with it is said and leaves the others alone. */
    private interface Step {
        void run() throws IOException;
    }

    private void guarded(final String container, final Step step) {
        try {
            step.run();
        } catch (final TaskReservations.ContainerNameTaken ex) {
            // It is being stopped, removed or brought back: looked at again at the next pass.
        } catch (final IOException | RuntimeException ex) {
            ProgramLog.failed(
                    "porelod: the ports of "
                            + container
                            + " were not looked at, tried again each pass: "
                            + ex.getMessage(),
                    "a task's ports were not looked at",
                    ex);
        }
    }

    private Path state(final String container) {
        return context.paths().tasks().containerState(container);
    }

    private Path pid(final String container) {
        return state(container).resolve(NetworkServices.KEEPER + ".pid");
    }

    private NetworkServices.@Nullable Keeper recorded(final String container) {
        return NetworkServices.keeper(TaskHelpers.readFrom(state(container)).helpers())
                .orElse(null);
    }

    /** Takes the ports, which are kept until the task is seen stopped. */
    private Looked taken(final String container) throws IOException {
        final NetworkServices.Keeper keeper = recorded(container);
        return new Looked(
                keeper,
                keeper == null
                        ? List.of()
                        : held.computeIfAbsent(container, none -> new HeldPorts())
                                .take(keeper.tcp(), keeper.udp()));
    }

    private void settle(final String container, final Looked found) throws IOException {
        final NetworkServices.Keeper keeper = found.keeper();
        if (keeper == null) {
            // Something held ports for it, so its record is lost, not empty.
            if (Files.exists(pid(container))) {
                reserved(
                        container,
                        () -> {
                            if (recorded(container) == null) {
                                stop(
                                        container,
                                        "the record of the ports held for it does not read");
                            }
                        });
            }
            return;
        }
        if (TaskLifecycle.alive(pid(container))) {
            return;
        }
        if (found.missing().isEmpty()) {
            reserved(container, () -> start(container, keeper));
        } else {
            reserved(
                    container,
                    () ->
                            stop(
                                    container,
                                    "what held its ports on this host ended, and these could not be"
                                            + " had back: "
                                            + String.join(", ", found.missing())));
        }
    }

    /** Does a step while no stop, removal or resume of the task goes on, if it still runs. */
    private void reserved(final String container, final Step step) throws IOException {
        // Its own reservation alone: the account's lock would hold every other task's start.
        try (var reservation = new TaskReservations(context).resume(container).orElse(null)) {
            if (runs(container)) {
                step.run();
            }
        }
    }

    private boolean runs(final String container) {
        return context.containers().poreloTasks().stream()
                .filter(ContainerSummary::running)
                .anyMatch(task -> task.name().equals(container));
    }

    private void start(final String container, final NetworkServices.Keeper keeper)
            throws IOException {
        FileLocks.holding(
                TaskLifecycle.resumeLock(state(container), container),
                () -> {
                    if (!TaskLifecycle.alive(pid(container))) {
                        begin(container, keeper);
                    }
                    return true;
                });
    }

    private void begin(final String container, final NetworkServices.Keeper keeper)
            throws IOException {
        final Path output = state(container).resolve(NetworkServices.KEEPER + ".log");
        final Process begun =
                new ProcessBuilder(
                                HelperScope.command(
                                        container, NetworkServices.KEEPER, keeper.command()))
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.appendTo(output.toFile()))
                        .start();
        final boolean up =
                TaskResumer.cameUp(
                        context,
                        begun,
                        pid(container),
                        HelperPid.deadline(context.limits().machines(GateWiring.HELPER_PATIENCE)));
        // A task that ended by itself meanwhile has nobody left to end it.
        if (up && runs(container)) {
            log.accept(container + ": what holds its ports had ended and was started again");
            return;
        }
        HelperPid.end(
                begun.toHandle(),
                context.limits().machines(GateWiring.HELPER_GRACE),
                context.limits());
        if (!up) {
            log.accept(
                    container
                            + ": what holds its ports did not come up again, tried again each pass;"
                            + " see "
                            + output);
        }
    }

    private void stop(final String container, final String why) {
        final TaskControl.Stopped stopped =
                new TaskControl(context)
                        .stopRunning(
                                container,
                                () ->
                                        EventLog.record(
                                                context,
                                                EventLog.TASK_STOPPED,
                                                "",
                                                container,
                                                "stopped by porelod: " + why));
        log.accept(
                container
                        + (stopped.outcome() == TaskControl.Outcome.STOPPED
                                        && stopped.surviving().isEmpty()
                                ? ": stopped, since "
                                : ": could not be stopped, tried again each pass, though ")
                        + why);
    }

    /** Lets go of every port. */
    @Override
    public void close() {
        held.values().forEach(HeldPorts::close);
        held.clear();
    }
}
