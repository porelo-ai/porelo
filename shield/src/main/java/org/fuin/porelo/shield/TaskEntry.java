package org.fuin.porelo.shield;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongFunction;
import org.fuin.porelo.runtime.RuntimeUnreachable;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.fuin.porelo.runtime.container.TaskPid;
import org.fuin.porelo.runtime.container.TaskProcesses;
import org.jspecify.annotations.Nullable;

/**
 * The one way into one run of a task: its network namespace and its root, entered by the process id
 * of the run's init process, and the helper options that carry that process to a helper.
 *
 * <p>Every way in asks right before whether the run still goes on, and gives nothing unless it
 * does: a run that ended, and one the runtime could not answer for, are never entered. A check
 * before proves nothing about the process id {@code nsenter} or {@code /proc/<pid>/root} resolves
 * later, so whatever uses the way in is confirmed again once it is fixed: a helper that entered the
 * network waits at its {@link JoinGate} until its starter asked again, and a change through the
 * network or a socket bound through the root is asked for once it is done. A process id is not
 * reused while its process lives, so a run that still goes on after the entry is the one entered. A
 * task stopped and started again under the same name is another run, so an entry of the earlier one
 * never reaches the later.
 *
 * <p>A helper is told the process by {@value #PID} or {@value #BIND_IN} with {@value #PID_STARTED},
 * written and read here alone; a saved command keeps that form over an update, and {@link #rewrite}
 * gives it the process of a new run.
 */
public final class TaskEntry {

    /** The option that names the run's process to a helper that enters its network. */
    public static final String PID = "--pid";

    /** The option that names when that process started, without which a helper refuses. */
    public static final String PID_STARTED = "--pid-started";

    /** The option that names the run's process whose root a helper binds a socket in. */
    public static final String BIND_IN = "--bind-in";

    /** The option of {@code nsenter} that names the process whose namespace is entered. */
    static final String TARGET = "--target";

    /** The options whose value is the process id, in every place a saved command holds them. */
    private static final Set<String> NAMING_THE_ID = Set.of(PID, BIND_IN, TARGET);

    private final @Nullable TaskContainers containers;

    private final TaskProcesses processes;

    private final TaskPid process;

    /** The container whose run a helper binds, or {@code null} once bound or for none. */
    private final @Nullable String container;

    /** The run's mark, once known. */
    private volatile @Nullable RunMark mark;

    private TaskEntry(
            final @Nullable TaskContainers containers,
            final TaskProcesses processes,
            final TaskPid process,
            final @Nullable String container,
            final @Nullable RunMark mark) {
        this.containers = containers;
        this.processes = processes;
        this.process = process;
        this.container = container;
        this.mark = mark;
    }

    /**
     * Returns the entry of a container's current run.
     *
     * @param containers Where the run is asked.
     * @param processes Where its process is read.
     * @param container The container.
     * @return The entry, or empty when the container has no run.
     * @throws RuntimeUnreachable If the runtime cannot be asked or the run changed while it was
     *     read.
     */
    public static Optional<TaskEntry> current(
            final TaskContainers containers,
            final TaskProcesses processes,
            final String container) {
        final Optional<RunMark> run = containers.markOf(container);
        if (run.isEmpty()) {
            return Optional.empty();
        }
        return of(containers, processes, run.get());
    }

    /**
     * Returns the entry of the run a mark names, whether or not that run still goes on.
     *
     * @param containers Where the run is asked.
     * @param processes Where its process is read.
     * @param mark The run's mark.
     * @return The entry, or empty for a mark the runtime did not give.
     */
    public static Optional<TaskEntry> of(
            final TaskContainers containers, final TaskProcesses processes, final RunMark mark) {
        return processes
                .processOf(mark)
                .map(found -> new TaskEntry(containers, processes, found, null, mark));
    }

    /**
     * Reads what a starter wrote as {@value #PID} or {@value #BIND_IN} with {@value #PID_STARTED},
     * for a helper that is told its task's container: the entry is that container's run whose
     * process it is, bound at the first question, and ended when the container runs another.
     *
     * @param containers Where the run is asked.
     * @param processes Where the process is read.
     * @param container The task's container.
     * @param pid The value of {@value #PID} or {@value #BIND_IN}.
     * @param started The value of {@value #PID_STARTED}.
     * @return The entry.
     * @throws NumberFormatException If {@code started} is no count of clock ticks.
     */
    public static TaskEntry given(
            final TaskContainers containers,
            final TaskProcesses processes,
            final String container,
            final long pid,
            final String started) {
        return new TaskEntry(containers, processes, TaskPid.parse(pid, started), container, null);
    }

    /**
     * Reads what a starter wrote as {@value #PID} or {@value #BIND_IN} with {@value #PID_STARTED},
     * for a helper that is not told its task's container: whether the run goes on is asked of the
     * host's process table, as that process still being the one that started then.
     *
     * @param processes Where the process is read.
     * @param pid The value of {@value #PID} or {@value #BIND_IN}.
     * @param started The value of {@value #PID_STARTED}.
     * @return The entry.
     * @throws NumberFormatException If {@code started} is no count of clock ticks.
     */
    public static TaskEntry given(
            final TaskProcesses processes, final long pid, final String started) {
        return new TaskEntry(null, processes, TaskPid.parse(pid, started), null, null);
    }

    /**
     * Asks whether the run goes on, never from an earlier answer.
     *
     * @return {@link RunAnswer#RUNS} only when the runtime confirms it now.
     */
    public RunAnswer ask() {
        try {
            return asked();
        } catch (final RuntimeUnreachable ex) {
            // Never read as an answer: a run nobody could confirm is not entered.
            return RunAnswer.UNANSWERED;
        }
    }

    private RunAnswer asked() {
        final RunMark known = mark;
        final TaskContainers asked = containers;
        if (known != null && asked != null) {
            return asked.ask(known);
        }
        if (asked == null || container == null) {
            return processes.holds(process) ? RunAnswer.RUNS : RunAnswer.ENDED;
        }
        final Optional<RunMark> now = asked.markOf(container);
        if (now.isEmpty() || !processes.processOf(now.get()).equals(Optional.of(process))) {
            // No run, or another run than the one the starter named.
            return RunAnswer.ENDED;
        }
        mark = now.get();
        return RunAnswer.RUNS;
    }

    /**
     * Returns the run's mark, binding a helper's entry to its container's run first where it is not
     * yet bound.
     *
     * @return The mark, or empty when the run ended, the runtime could not answer, or the helper
     *     was not told its container.
     */
    public Optional<RunMark> mark() {
        final RunMark known = mark;
        if (known != null) {
            return Optional.of(known);
        }
        if (containers == null || container == null || ask() != RunAnswer.RUNS) {
            return Optional.empty();
        }
        return Optional.ofNullable(mark);
    }

    /**
     * Enters the run: gives the process id to what builds the way in, once the run was confirmed to
     * go on right before.
     *
     * @param <T> What is built.
     * @param how Builds the way in from the process id.
     * @return What was built, or empty when the run ended or the runtime could not answer.
     */
    public <T> Optional<T> enter(final LongFunction<T> how) {
        if (ask() != RunAnswer.RUNS) {
            return Optional.empty();
        }
        return Optional.of(how.apply(process.pid()));
    }

    /**
     * Returns the command that runs a program inside the run's network namespace.
     *
     * @param command Program and arguments.
     * @return The full command, or empty when the run ended or the runtime could not answer.
     */
    public Optional<List<String>> inNetwork(final List<String> command) {
        return enter(pid -> NamespaceRunner.inNamespace(pid, command));
    }

    /**
     * As {@link #inNetwork(List)}, with {@code nsenter} found where a caller finds its programs.
     *
     * @param command Program and arguments.
     * @param programs Finds {@code nsenter}.
     * @return The full command, or empty when the run ended or the runtime could not answer.
     */
    Optional<List<String>> inNetwork(
            final List<String> command, final java.util.function.Function<String, Path> programs) {
        return enter(pid -> NamespaceRunner.inNamespace(pid, command, programs));
    }

    /**
     * Tells whether a command enters a task's network, as {@link #inNetwork} builds it: such a
     * helper is held at its {@link JoinGate} until its starter confirmed the run it entered.
     *
     * @param command A command, as started or saved.
     * @return Whether it names the process whose network {@code nsenter} enters.
     */
    public static boolean entersNetwork(final List<String> command) {
        return command.contains(TARGET);
    }

    /**
     * Returns the path of the run's root, as the host reaches it.
     *
     * @return The path, or empty when the run ended or the runtime could not answer.
     */
    public Optional<Path> root() {
        return enter(pid -> Path.of("/proc", String.valueOf(pid), "root"));
    }

    /**
     * Returns one helper option with this run's value: the process id for {@value #PID} and {@value
     * #BIND_IN}, its start for {@value #PID_STARTED}.
     *
     * @param name The option.
     * @return The option and its value, as two words.
     * @throws IllegalArgumentException For any other option.
     */
    public List<String> option(final String name) {
        if (PID_STARTED.equals(name)) {
            return List.of(name, process.format());
        }
        if (NAMING_THE_ID.contains(name)) {
            return List.of(name, String.valueOf(process.pid()));
        }
        throw new IllegalArgumentException(name + " carries no run of a task");
    }

    /**
     * Tells whether a saved command names when its process started, without which it cannot be
     * given a new run's.
     *
     * @param command The saved command.
     * @return Whether {@value #PID_STARTED} has a value in it.
     */
    public static boolean carriesStart(final List<String> command) {
        final int flag = command.indexOf(PID_STARTED);
        return flag >= 0 && flag + 1 < command.size() && !command.get(flag + 1).startsWith("--");
    }

    /**
     * Gives a saved command this run's process wherever it names one: every value of {@value #PID},
     * {@value #BIND_IN}, {@value #PID_STARTED} and {@code nsenter}'s {@value #TARGET}, the prefix
     * that enters the namespace included.
     *
     * @param saved The command as it was saved for an earlier run.
     * @return The command for this run.
     * @throws IllegalArgumentException If it names no start of its process.
     */
    public List<String> rewrite(final List<String> saved) {
        if (!carriesStart(saved)) {
            throw new IllegalArgumentException(
                    "a saved helper names no start of the task's process");
        }
        final List<String> updated = new ArrayList<>(saved);
        for (int at = 0; at + 1 < updated.size(); at++) {
            final String word = updated.get(at);
            if (PID_STARTED.equals(word)) {
                updated.set(at + 1, process.format());
            } else if (NAMING_THE_ID.contains(word)) {
                updated.set(at + 1, String.valueOf(process.pid()));
            }
        }
        return List.copyOf(updated);
    }

    @Override
    public String toString() {
        final RunMark known = mark;
        return known == null ? "process " + process.pid() : "run " + known;
    }
}
