package org.fuin.porelo.app.task;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.runtime.container.ContainerState;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Stops every task not confirmed inactive and every helper any of them started.
 *
 * <p>Split out of {@link PanicCommand} so the daemon serves the same operation rather than a second
 * one. The reason this matters more here than elsewhere: an interface that shelled out to {@code
 * porelo panic} would be running a command, and this is the one command somebody reaches for when
 * they do not know what is wrong - the worst possible moment for two implementations to differ
 * about what "stop everything" means.
 *
 * <p><strong>It stops; it never removes.</strong> The workspace, the logs and whatever never
 * reached the gate all survive, and {@code task attach} offers to bring a task back with the work
 * it had.
 */
public final class TaskPanic {

    /**
     * One task this stopped, or would have stopped.
     *
     * @param name Container name.
     * @param helpers How many helper processes it had.
     * @param surviving Containers and helpers that survived their stop.
     */
    public record Stopped(String name, long helpers, List<String> surviving) {

        /**
         * Returns this as plain values, for a caller that has to put it on a wire.
         *
         * @return The task.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("helpers", helpers);
            map.put("surviving", surviving);
            return map;
        }
    }

    /**
     * What a panic did, or would have done.
     *
     * @param tasks Every task whose identity was not confirmed inactive, in stop order.
     * @param surviving Every container and helper that outlived its stop, across all tasks.
     * @param previewed Whether this only listed what would happen.
     * @param journalled The journal's line, or empty.
     * @param unrecorded Why the end of a task's record could not be written, one line per task.
     * @param hold The emergency hold that stands after the stop, or on a preview the one already
     *     standing; {@code null} when none stands, it could not be written, or the stop holds
     *     nothing.
     * @param holdFailed Why the hold, or its event, could not be written; {@code null} when it was.
     */
    public record Result(
            List<Stopped> tasks,
            List<String> surviving,
            boolean previewed,
            String journalled,
            List<String> unrecorded,
            StartsHolds.@Nullable Hold hold,
            @Nullable String holdFailed) {

        /**
         * @return How many tasks stopped with nothing left running.
         */
        public int clean() {
            return (int) tasks.stream().filter(task -> task.surviving().isEmpty()).count();
        }
    }

    private final PoreloContext context;

    /**
     * Constructor with the context to act on.
     *
     * @param context Where the runtime and the paths come from.
     */
    public TaskPanic(PoreloContext context) {
        this.context = context;
    }

    /**
     * Stops every task not confirmed inactive, or reports what that would stop.
     *
     * @param preview Whether to list rather than stop.
     * @return What happened, or would have.
     */
    public Result panic(boolean preview) {
        return panic(preview, "cli");
    }

    /**
     * Stops every task not confirmed inactive, or reports what that would stop, and journals a stop
     * - even of nothing.
     *
     * @param preview Whether to list rather than stop.
     * @param via What asked: {@code cli} or {@code daemon}.
     * @return What happened, or would have, and the journal's line; empty for a preview or when it
     *     could not be written.
     */
    public Result panic(boolean preview, String via) {
        return panic(preview, via, true);
    }

    /**
     * Stops every task not confirmed inactive, or reports what that would stop, and journals a stop
     * - even of nothing; holding the account's unattended starts only when asked.
     *
     * <p>Only {@code porelo panic} holds: {@code task stop --all} stops, as {@code task stop} stops
     * one, and leaves the starts as they are.
     *
     * @param preview Whether to list rather than stop.
     * @param via What asked: {@code cli} or {@code daemon}.
     * @param holding Whether the stop sets the emergency hold.
     * @return What happened, or would have.
     */
    public Result panic(boolean preview, String via, boolean holding) {

        // The hold first, before anything is listed: a start that begins while the tasks are
        // stopped is held, and one that a hold could not be written for is stopped all the same.
        final StartsHolds holds = new StartsHolds(context);
        final StartsHolds.Setting setting;
        if (!holding) {
            setting = new StartsHolds.Setting(null, null);
        } else if (preview) {
            setting = new StartsHolds.Setting(holds.emergency(), null);
        } else {
            setting = holds.holdEmergency("person:" + ("daemon".equals(via) ? "socket" : via));
        }

        final List<String> unrecorded = new ArrayList<>();
        final Map<String, ContainerState> running = reached(unrecorded);

        if (preview) {
            return new Result(
                    running.keySet().stream()
                            .map(
                                    task ->
                                            new Stopped(
                                                    task,
                                                    TaskLifecycle.running(
                                                                    context.paths()
                                                                            .tasks()
                                                                            .containerState(task))
                                                            .size(),
                                                    List.of()))
                            .toList(),
                    List.of(),
                    true,
                    "",
                    List.copyOf(unrecorded),
                    setting.hold(),
                    setting.failed());
        }

        final TaskControl control = new TaskControl(context);
        final List<Stopped> stopped = new ArrayList<>();
        final List<String> surviving = new ArrayList<>();

        for (final var entry : running.entrySet()) {
            final String task = entry.getKey();
            // Through the same operation 'task stop' uses, so a panic writes down what a task held
            // that never reached the gate, exactly as a deliberate stop does. A faster path that
            // skipped that would lose the one record of what was lost.
            try {
                final TaskControl.Stopped result = control.stop(task, entry.getValue());
                stopped.add(new Stopped(task, result.helpers(), result.surviving()));
                surviving.addAll(result.surviving());
                if (!result.recorded()) {
                    unrecorded.add(result.unrecorded());
                }
            } catch (final RuntimeException ex) {
                // A panic stops every task whatever its records say: one it cannot stop the usual
                // way is stopped by the id Porelo recorded, and one it cannot stop at all is named.
                if (entry.getValue() == ContainerState.TERMINAL) {
                    // Nothing runs to stop: what failed is its end, which stays open.
                    unrecorded.add(task + ": its end was not written: " + ex.getMessage());
                    stopped.add(new Stopped(task, 0, List.of()));
                    continue;
                }
                final String id = context.recordedId(task);
                if (id != null && context.containers().stop(id)) {
                    stopped.add(new Stopped(task, 0, List.of()));
                } else {
                    stopped.add(new Stopped(task, 0, List.of(task)));
                    surviving.add(task);
                }
            }
        }
        return new Result(
                List.copyOf(stopped),
                List.copyOf(surviving),
                false,
                journal(via, stopped.stream().map(Stopped::name).toList(), surviving),
                List.copyOf(unrecorded),
                setting.hold(),
                setting.failed());
    }

    /**
     * Public for {@code app}, {@code app.project}, which use it from their own packages.
     *
     * @return The tasks whose container is not confirmed inactive; never one a restart stopped.
     */
    public List<String> candidates() {
        final Map<String, String> identities = identities();
        return context.containers().containerStates().stream()
                .filter(row -> row.state() == ContainerState.UNCONFIRMED)
                .filter(row -> identities.containsKey(row.id()))
                .map(
                        row ->
                                java.util.Objects.requireNonNull(
                                        identities.get(row.id()), "matched recorded identity"))
                .toList();
    }

    /**
     * The tasks a panic reaches, each with the state its container was found in: those not
     * confirmed inactive, and those whose container does not run but whose work record is still
     * open, which a restart of the machine leaves. Records that cannot be read add nothing but a
     * line to {@code unrecorded}: every task not confirmed inactive is stopped whatever they say.
     */
    private Map<String, ContainerState> reached(final List<String> unrecorded) {
        final Map<String, String> identities = identities();
        java.util.Set<String> open = java.util.Set.of();
        try {
            open = new TaskRunRecords(context).open();
        } catch (final java.io.IOException | RuntimeException ex) {
            unrecorded.add("the work records could not be read: " + ex.getMessage());
        }
        final Map<String, ContainerState> found = new LinkedHashMap<>();
        for (final var row : context.containers().containerStates()) {
            final String name = identities.get(row.id());
            if (name == null) continue;
            if (row.state() == ContainerState.UNCONFIRMED
                    || row.state() == ContainerState.TERMINAL && open.contains(name)) {
                found.put(name, row.state());
            }
        }
        return found;
    }

    /** The recorded tasks by their container id. */
    private Map<String, String> identities() {
        // Inventory rows follow current names and display state, so they can hide a task still
        // stopping.
        final java.util.Set<String> names = new java.util.TreeSet<>();
        for (final java.nio.file.Path root :
                List.of(
                        context.paths().xdg().runtime(),
                        context.paths().xdg().state().resolve("tasks"))) {
            if (java.nio.file.Files.notExists(root)) continue;
            try (java.util.stream.Stream<java.nio.file.Path> entries =
                    java.nio.file.Files.list(root)) {
                entries.filter(java.nio.file.Files::isDirectory)
                        .map(path -> path.getFileName().toString())
                        .filter(org.fuin.porelo.runtime.ContainerName::isTask)
                        .forEach(names::add);
            } catch (final java.io.IOException ex) {
                throw new java.io.UncheckedIOException("cannot list recorded tasks in " + root, ex);
            }
        }
        final Map<String, String> identities = new LinkedHashMap<>();
        for (final String name : names) {
            final String id = context.recordedId(name);
            if (id != null) identities.put(id, name);
        }
        return identities;
    }

    /**
     * Writes one line for a stop of everything. A failed write never holds a stop back: the tasks
     * are stopped already, and the line is answered empty.
     */
    private String journal(
            final String via, final List<String> stopped, final List<String> surviving) {
        String host;
        try {
            host =
                    java.nio.file.Files.readString(
                                    java.nio.file.Path.of("/proc/sys/kernel/hostname"))
                            .strip();
        } catch (final java.io.IOException | RuntimeException ex) {
            host = "unknown";
        }
        final String line =
                java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
                        + " user="
                        + System.getProperty("user.name")
                        + " host="
                        + host
                        + " via="
                        + via
                        + " stopped="
                        + (stopped.isEmpty() ? "none" : String.join(",", stopped))
                        + " surviving="
                        + (surviving.isEmpty() ? "none" : String.join(",", surviving));
        if (!stopped.isEmpty() || !surviving.isEmpty()) {
            // Only when it stopped something or failed to: a stop of nothing changed nothing.
            EventLog.record(
                    context,
                    EventLog.STOPPED_ALL,
                    "",
                    "",
                    "via "
                            + via
                            + ", stopped "
                            + (stopped.isEmpty() ? "none" : String.join(",", stopped))
                            + ", surviving "
                            + (surviving.isEmpty() ? "none" : String.join(",", surviving)));
        }
        try {
            final java.nio.file.Path file = context.paths().stopJournal();
            Directories.create(file.getParent());
            java.nio.file.Files.writeString(
                    file,
                    line + "\n",
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
            return line;
        } catch (final java.io.IOException ex) {
            return "";
        }
    }
}
