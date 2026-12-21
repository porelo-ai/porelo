package org.fuin.porelo.runtime;

import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.RuntimeFactory;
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

/** The container runtimes a test outside the runtime hands its context. */
public final class TestRuntimes {

    /** A probe of a task's network block that shows it holding, without running anything. */
    public static final TaskNetwork HOLDING =
            (container, target, listening) -> new ProbeResult.Holds();

    /**
     * Podman over the context's own runner: for a test that pins what is asked of podman, its
     * answers given by that runner. Its network probe holds without running: a unit test has no
     * task to probe, and the probe has tests of its own.
     */
    public static final RuntimeFactory PODMAN = probing(HOLDING);

    private TestRuntimes() {}

    /**
     * Podman over the context's own runner, with the network probe given.
     *
     * @param network The probe a task's start asks.
     * @return The factory.
     */
    public static RuntimeFactory probing(final TaskNetwork network) {
        return settings -> new Probed(Podman.of(settings), network, true);
    }

    /**
     * Podman over the context's own runner, with the network probe given, as a runtime that cannot
     * start a stopped container again: for a test of what Porelo does on such a runtime.
     *
     * @param network The probe a task's start asks.
     * @return The factory.
     */
    public static RuntimeFactory withoutRestarts(final TaskNetwork network) {
        return settings -> new Probed(Podman.of(settings), network, false);
    }

    /**
     * A runtime whose network probe is the one given, and every other role the runtime's own.
     *
     * @param runtime The runtime.
     * @param network The probe.
     * @param restarting Whether it has the runtime's restarts or none.
     */
    private record Probed(ContainerRuntime runtime, TaskNetwork network, boolean restarting)
            implements ContainerRuntime {

        @Override
        public TaskContainers containers() {
            return runtime.containers();
        }

        @Override
        public java.util.Optional<TaskRestarts> restarts() {
            return restarting ? runtime.restarts() : java.util.Optional.empty();
        }

        @Override
        public TaskCommands commands() {
            return runtime.commands();
        }

        @Override
        public TaskFiles files() {
            return runtime.files();
        }

        @Override
        public TaskSessions sessions() {
            return runtime.sessions();
        }

        @Override
        public TaskImages images() {
            return runtime.images();
        }

        @Override
        public RuntimeFacts facts() {
            return runtime.facts();
        }

        @Override
        public TaskProcesses processes() {
            return runtime.processes();
        }

        @Override
        public RuntimeHost host() {
            return runtime.host();
        }
    }
}
