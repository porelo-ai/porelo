package org.fuin.porelo.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.runtime.container.RunMark;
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

/** A task's one run, with a process identity, whose lifetime a namespace-entry test controls. */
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

    /** The mark of the one run this fixture's container has. */
    public final RunMark mark;

    public final List<String> calls = new ArrayList<>();

    private final BooleanSupplier holding;

    public TaskProcessFixture(final TaskPid process, final BooleanSupplier holding) {
        this.process = process;
        this.holding = holding;
        this.mark = new RunMark("fixture/" + process.pid() + "/" + process.started());
    }

    /** Keeps the context's other runtime roles, replacing its processes and its runs' answers. */
    public PoreloContext on(final PoreloContext context) {
        final ContainerRuntime runtime = context.runtime();
        return context.withRuntimes(
                settings ->
                        new WithProcesses(
                                runtime, this, new MarkedContainers(runtime.containers(), this)));
    }

    /**
     * Returns the entry of this fixture's run, asked through a context {@link #on} gave.
     *
     * @param fixed The context with this fixture's roles.
     * @return The entry.
     */
    public org.fuin.porelo.shield.TaskEntry entry(final PoreloContext fixed) {
        return org.fuin.porelo.shield.TaskEntry.of(fixed.containers(), this, mark).orElseThrow();
    }

    /**
     * Returns this fixture's process as a starter writes it for a helper, without a container to
     * ask: what a helper's options are built from.
     *
     * @return The entry.
     */
    public org.fuin.porelo.shield.TaskEntry entry() {
        return org.fuin.porelo.shield.TaskEntry.given(this, process.pid(), process.format());
    }

    @Override
    public Optional<TaskPid> processOf(final RunMark asked) {
        if (!asked.equals(mark)) {
            throw new AssertionError("the process must be read by the mark the run was given");
        }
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
    public Optional<Boolean> endedForMemory(final String container) {
        return Optional.empty();
    }

    @Override
    public java.util.OptionalLong addedPaths(final String container, final List<String> without) {
        return java.util.OptionalLong.of(0);
    }

    private record WithProcesses(
            ContainerRuntime runtime, TaskProcesses told, TaskContainers containers)
            implements ContainerRuntime {

        @Override
        public java.util.Optional<TaskProcesses> processes() {
            return java.util.Optional.of(told);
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
        public java.util.Optional<TaskImages> images() {
            return runtime.images();
        }

        @Override
        public RuntimeFacts facts() {
            return runtime.facts();
        }

        @Override
        public java.util.Optional<RuntimeHost> host() {
            return runtime.host();
        }

        @Override
        public TaskNetwork network() {
            return runtime.network();
        }
    }

    /** A container's runs as this fixture has them: one run, going on while it holds. */
    private record MarkedContainers(TaskContainers runtime, TaskProcessFixture fixture)
            implements TaskContainers {

        @Override
        public Optional<RunMark> markOf(final String container) {
            fixture.calls.add("markOf " + container);
            return Optional.of(fixture.mark);
        }

        @Override
        public RunAnswer ask(final RunMark asked) {
            fixture.calls.add("ask");
            if (!asked.equals(fixture.mark)) {
                throw new AssertionError("the check must use the mark given to the caller");
            }
            return fixture.holding.getAsBoolean() ? RunAnswer.RUNS : RunAnswer.ENDED;
        }

        @Override
        public List<org.fuin.porelo.runtime.ContainerSummary> poreloTasks() {
            return runtime.poreloTasks();
        }

        @Override
        public List<org.fuin.porelo.runtime.ContainerSummary> poreloTasksSoon() {
            return runtime.poreloTasksSoon();
        }

        @Override
        public List<org.fuin.porelo.runtime.ContainerSummary> taskCandidates() {
            return runtime.taskCandidates();
        }

        @Override
        public List<String> poreloContainers() {
            return runtime.poreloContainers();
        }

        @Override
        public List<org.fuin.porelo.runtime.container.IdentityState> containerStates() {
            return runtime.containerStates();
        }

        @Override
        public org.fuin.porelo.runtime.container.ContainerState stateOf(final String id) {
            return runtime.stateOf(id);
        }

        @Override
        public Optional<String> idOf(final String container) {
            return runtime.idOf(container);
        }

        @Override
        public Optional<String[]> imageOf(final String container) {
            return runtime.imageOf(container);
        }

        @Override
        public java.util.Map<String, String> loginContainers(final String label) {
            return runtime.loginContainers(label);
        }

        @Override
        public String create(final org.fuin.porelo.runtime.ContainerDescription description) {
            return runtime.create(description);
        }

        @Override
        public void start(final String container) {
            runtime.start(container);
        }

        @Override
        public boolean stop(final String container) {
            return runtime.stop(container);
        }

        @Override
        public @org.jspecify.annotations.Nullable String remove(final String container) {
            return runtime.remove(container);
        }

        @Override
        public @org.jspecify.annotations.Nullable String forceRemove(final String container) {
            return runtime.forceRemove(container);
        }
    }
}
