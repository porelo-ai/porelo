package org.fuin.porelo.runtime.recording;

import java.util.Optional;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.RuntimeFacts;
import org.fuin.porelo.runtime.container.RuntimeHost;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.fuin.porelo.runtime.container.TaskImages;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.fuin.porelo.runtime.container.TaskProcesses;
import org.fuin.porelo.runtime.container.TaskRestarts;
import org.fuin.porelo.runtime.container.TaskSessions;

/**
 * A container runtime in memory with only the roles every runtime has: it builds and holds no
 * images, tells no process of its tasks and has no host of its own, as a runtime that runs its
 * tasks elsewhere. Its other roles are the {@link RecordingRuntime}'s, over one {@link
 * RecordingRuntime.State}, so a test sets up and reads back what it holds as it does there.
 */
public final class BareRuntime implements ContainerRuntime {

    private final RecordingRuntime recording = new RecordingRuntime();

    /**
     * Returns what it holds.
     *
     * @return The state.
     */
    public RecordingRuntime.State state() {
        return recording.state();
    }

    @Override
    public TaskContainers containers() {
        return recording.containers();
    }

    @Override
    public Optional<TaskRestarts> restarts() {
        return recording.restarts();
    }

    @Override
    public TaskCommands commands() {
        return recording.commands();
    }

    @Override
    public TaskFiles files() {
        return recording.files();
    }

    @Override
    public TaskSessions sessions() {
        return recording.sessions();
    }

    /**
     * {@inheritDoc}
     *
     * <p>It has none: a task starts from the image it names, as it is.
     */
    @Override
    public Optional<TaskImages> images() {
        return Optional.empty();
    }

    @Override
    public RuntimeFacts facts() {
        return recording.facts();
    }

    /**
     * {@inheritDoc}
     *
     * <p>It has none: its tasks run elsewhere, so none of their processes is one of this machine's.
     */
    @Override
    public Optional<TaskProcesses> processes() {
        return Optional.empty();
    }

    /**
     * {@inheritDoc}
     *
     * <p>It has none: it needs nothing of this machine and tells nothing about it.
     */
    @Override
    public Optional<RuntimeHost> host() {
        return Optional.empty();
    }

    @Override
    public TaskNetwork network() {
        return recording.network();
    }
}
