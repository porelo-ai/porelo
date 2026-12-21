package org.fuin.porelo.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.RuntimeFacts;
import org.fuin.porelo.runtime.container.RuntimeHost;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.fuin.porelo.runtime.container.TaskImages;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.fuin.porelo.runtime.container.TaskPid;
import org.fuin.porelo.runtime.container.TaskProcesses;
import org.fuin.porelo.runtime.container.TaskSessions;

/** A process identity whose lifetime a namespace-entry test controls. */
public final class TaskProcessFixture implements TaskProcesses {

    /**
     * Names every XDG directory inside a test's own directory: the defaults would be the running
     * account's real ones, where a test must never write.
     *
     * @param dir The test's directory.
     * @return The environment lookup.
     */
    public static java.util.function.Function<String, String> inside(final java.nio.file.Path dir) {
        return name ->
                switch (name) {
                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                    default -> null;
                };
    }

    public final TaskPid process;

    public final List<String> calls = new ArrayList<>();

    private final BooleanSupplier holding;

    public TaskProcessFixture(final TaskPid process, final BooleanSupplier holding) {
        this.process = process;
        this.holding = holding;
    }

    /** Keeps the context's other runtime roles, replacing only its processes. */
    public PoreloContext on(final PoreloContext context) {
        final ContainerRuntime runtime = context.runtime();
        return context.withRuntimes(settings -> new WithProcesses(runtime, this));
    }

    @Override
    public Optional<Long> pidOf(final String container) {
        throw new AssertionError("a namespace entry needs processOf, never a bare pid");
    }

    @Override
    public Optional<TaskPid> processOf(final String container) {
        calls.add("processOf " + container);
        return Optional.of(process);
    }

    @Override
    public boolean holds(final TaskPid found) {
        calls.add("holds");
        if (!found.equals(process)) {
            throw new AssertionError("the check must use the identity given to the caller");
        }
        return holding.getAsBoolean();
    }

    @Override
    public Optional<List<List<String>>> processes(final String container) {
        return Optional.empty();
    }

    @Override
    public long addedPaths(final String container) {
        return 0;
    }

    private record WithProcesses(ContainerRuntime runtime, TaskProcesses processes)
            implements ContainerRuntime {

        @Override
        public TaskContainers containers() {
            return runtime.containers();
        }

        @Override
        public java.util.Optional<org.fuin.porelo.runtime.container.TaskRestarts> restarts() {
            return runtime.restarts();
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
        public RuntimeHost host() {
            return runtime.host();
        }

        @Override
        public TaskNetwork network() {
            return runtime.network();
        }
    }
}
