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
 * The {@link RecordingRuntime} with one of its image, process and host roles left out, for a caller
 * that has to name the one role missing. {@link BareRuntime} lacks all three.
 */
public final class LackingRuntime implements ContainerRuntime {

    private final RecordingRuntime recording = new RecordingRuntime();

    private final boolean images;

    private final boolean processes;

    private final boolean host;

    private LackingRuntime(final boolean images, final boolean processes, final boolean host) {
        this.images = images;
        this.processes = processes;
        this.host = host;
    }

    /**
     * Returns one that builds and holds no images and has its host.
     *
     * @return It.
     */
    public static LackingRuntime withoutImages() {
        return new LackingRuntime(false, true, true);
    }

    /**
     * Returns one that holds its images and has its host, and tells no process of its tasks.
     *
     * @return It.
     */
    public static LackingRuntime withoutProcesses() {
        return new LackingRuntime(true, false, true);
    }

    /**
     * Returns one that holds its images and has no host of its own.
     *
     * @return It.
     */
    public static LackingRuntime withoutHost() {
        return new LackingRuntime(true, true, false);
    }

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

    @Override
    public Optional<TaskImages> images() {
        return images ? recording.images() : Optional.empty();
    }

    @Override
    public RuntimeFacts facts() {
        return recording.facts();
    }

    @Override
    public Optional<TaskProcesses> processes() {
        return processes ? recording.processes() : Optional.empty();
    }

    @Override
    public Optional<RuntimeHost> host() {
        return host ? recording.host() : Optional.empty();
    }

    @Override
    public TaskNetwork network() {
        return recording.network();
    }
}
