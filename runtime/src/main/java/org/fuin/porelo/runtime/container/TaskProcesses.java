package org.fuin.porelo.runtime.container;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.fuin.porelo.core.process.MemoryGroup;
import org.fuin.porelo.wire.ProcessStart;

/** A task container's processes, as the host sees them. */
public interface TaskProcesses {

    /**
     * Returns the init process of the run a mark names, as the runtime read it when it gave the
     * mark: whether that run still goes on is {@link TaskContainers#ask}'s, asked right before the
     * process is used.
     *
     * @param mark A mark this runtime gave.
     * @return The process, or empty for a mark this runtime did not give.
     */
    Optional<TaskPid> processOf(RunMark mark);

    /**
     * Tells whether a process a starter named to a helper is still the one it was: alive, with the
     * start it had. A container that ended and a process id reused since both answer {@code false}.
     *
     * @param process The process as it was found.
     * @return Whether it is still that process.
     */
    default boolean holds(final TaskPid process) {
        return ProcessHandle.of(process.pid())
                .filter(ProcessHandle::isAlive)
                .flatMap(handle -> ProcessStart.ticks(handle.pid()))
                .map(ticks -> ticks == process.started())
                .orElse(false);
    }

    /**
     * Tells which of several runs still go on, from the host's process table alone and without
     * asking the runtime: for a watch that looks often, in one call for all it knows.
     *
     * @param marks Marks this runtime gave.
     * @return Those whose init process is still the one it was.
     */
    default Set<RunMark> goingOn(final Collection<RunMark> marks) {
        return marks.stream()
                .filter(mark -> processOf(mark).map(this::holds).orElse(false))
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Returns the group the kernel counts a run's memory in.
     *
     * @param mark The run.
     * @param machine Where the kernel's files are, from {@link MemoryGroup#machine}.
     * @return The group, or empty when that run is over or its group cannot be read.
     */
    default Optional<MemoryGroup> memoryOf(final RunMark mark, final Path machine) {
        return processOf(mark)
                .flatMap(
                        first ->
                                Optional.ofNullable(MemoryGroup.ofContainer(machine, first.pid())));
    }

    /**
     * Lists the processes running in a container, each by the words of its command line, as the
     * host's process table shows them.
     *
     * @param container Container name or id.
     * @return The words of each process, or empty when the runtime did not say.
     */
    Optional<List<List<String>>> processes(String container);

    /**
     * Returns how many paths the container has that its image does not.
     *
     * @param container Container name or id.
     * @param without Paths that are not counted, with everything below them: what Porelo put there.
     * @return How many paths were added, or empty when the runtime cannot say.
     */
    java.util.OptionalLong addedPaths(String container, List<String> without);

    /**
     * Tells whether the kernel ended any process of a stopped container because memory ran out, at
     * any time since its start and whichever bound was reached.
     *
     * @param container Container name or id.
     * @return Whether it did, or empty when the runtime did not say.
     */
    Optional<Boolean> endedForMemory(String container);
}
