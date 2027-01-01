package org.fuin.porelo.runtime;

import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.ContainerState;
import org.fuin.porelo.runtime.container.Guarantee;
import org.fuin.porelo.runtime.container.IdentityState;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.runtime.container.RunClient;
import org.fuin.porelo.runtime.container.RunMark;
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
import org.jspecify.annotations.Nullable;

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

    /**
     * Podman over the context's own runner, its network probe holding, whose containers answer
     * every run as ended, as podman does for a container that has exited: for a test of what
     * follows a container's end, its answer given here rather than stubbed in the test's runner.
     */
    public static final RuntimeFactory ENDED =
            settings -> new Probed(started(settings), HOLDING, true, Set.of(), true, true, true);

    private TestRuntimes() {}

    /**
     * Podman over the context's own runner, with the network probe given.
     *
     * @param network The probe a task's start asks.
     * @return The factory.
     */
    public static RuntimeFactory probing(final TaskNetwork network) {
        return settings ->
                new Probed(started(settings), network, true, Set.of(), false, true, true);
    }

    /**
     * Podman over the context's own runner, its network probe holding, as a runtime that does not
     * keep the guarantee given: for a test of what Porelo does on such a runtime.
     *
     * @param guarantee The guarantee it lacks.
     * @return The factory.
     */
    public static RuntimeFactory lacking(final Guarantee guarantee) {
        return settings ->
                new Probed(started(settings), HOLDING, true, Set.of(guarantee), false, true, true);
    }

    /**
     * When each process a test's runner names started: the host has none of them, so one instant
     * stands for each, and a run's mark is read the same each time it is asked.
     */
    private static final long STARTED = 100;

    /** Podman over the context's own runner, reading process starts as {@link #STARTED} says. */
    private static ContainerRuntime started(
            final org.fuin.porelo.runtime.container.RuntimeSettings settings) {
        return ((Podman) Podman.of(settings)).startedBy(pid -> java.util.Optional.of(STARTED));
    }

    /**
     * Podman over the context's own runner, with the network probe given, as a runtime that cannot
     * start a stopped container again: for a test of what Porelo does on such a runtime.
     *
     * @param network The probe a task's start asks.
     * @return The factory.
     */
    public static RuntimeFactory withoutRestarts(final TaskNetwork network) {
        return settings ->
                new Probed(started(settings), network, false, Set.of(), false, true, true);
    }

    /**
     * Podman over the context's own runner, its network probe holding, as a runtime that tells no
     * process of its tasks: for a test of what Porelo does on such a runtime.
     *
     * @return The factory.
     */
    public static RuntimeFactory withoutProcesses() {
        return settings ->
                new Probed(started(settings), HOLDING, true, Set.of(), false, false, true);
    }

    /**
     * Podman over the context's own runner, its network probe holding, whose tasks have no
     * forwarder in their image: for a test of a start whose network services do not come up.
     *
     * @return The factory.
     */
    public static RuntimeFactory withoutForwarder() {
        return settings ->
                new Probed(started(settings), HOLDING, true, Set.of(), false, true, false);
    }

    /**
     * A runtime whose network probe is the one given, and every other role the runtime's own.
     *
     * @param runtime The runtime.
     * @param network The probe.
     * @param restarting Whether it has the runtime's restarts or none.
     * @param lacking The guarantees its facts leave out of the runtime's own.
     * @param ended Whether its containers answer every run as ended.
     * @param processing Whether it has the runtime's processes or none.
     * @param forwarding Whether its tasks have their forwarder.
     */
    private record Probed(
            ContainerRuntime runtime,
            TaskNetwork network,
            boolean restarting,
            Set<Guarantee> lacking,
            boolean ended,
            boolean processing,
            boolean forwarding)
            implements ContainerRuntime {

        @Override
        public java.util.Optional<org.fuin.porelo.runtime.container.BuildContainers>
                buildContainers() {
            return runtime.buildContainers();
        }

        @Override
        public TaskContainers containers() {
            return new Made(runtime.containers(), ended);
        }

        @Override
        public Optional<TaskRestarts> restarts() {
            return restarting ? runtime.restarts() : Optional.empty();
        }

        @Override
        public TaskCommands commands() {
            return new Forwarded(runtime.commands(), forwarding);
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
            return lacking.isEmpty() ? runtime.facts() : new Lacking(runtime.facts(), lacking);
        }

        @Override
        public java.util.Optional<TaskProcesses> processes() {
            return processing ? runtime.processes() : Optional.empty();
        }

        @Override
        public java.util.Optional<RuntimeHost> host() {
            return runtime.host().map(OnPasta::new);
        }
    }

    /**
     * A runtime's commands in tasks whose forwarder is there, starts and listens, or is not there.
     * Everything else is the runtime's own.
     *
     * @param commands The runtime's own commands.
     * @param there Whether the forwarder is there.
     */
    private record Forwarded(TaskCommands commands, boolean there) implements TaskCommands {

        @Override
        public CommandResult ask(
                final String container,
                final Map<String, String> environment,
                final List<String> command) {
            return commands.ask(container, environment, command);
        }

        @Override
        public CommandResult askAsRun(
                final String container, final List<String> command, final Duration limit) {
            return commands.askAsRun(container, command, limit);
        }

        @Override
        public Process relay(
                final String container,
                final List<String> command,
                final ProcessBuilder.Redirect errors)
                throws java.io.IOException {
            return commands.relay(container, command, errors);
        }

        @Override
        public int asRoot(
                final String container, final List<String> command, final @Nullable Path input) {
            final int exit = commands.asRoot(container, command, input);
            return ForwarderSockets.started(command) ? there ? 0 : 1 : exit;
        }

        @Override
        public CommandResult askAsRoot(final String container, final List<String> command) {
            final CommandResult answer = commands.askAsRoot(container, command);
            return ForwarderSockets.asked(command)
                    ? new CommandResult(answer.command(), 0, ForwarderSockets.LISTENING, "")
                    : answer;
        }

        @Override
        public CommandResult askAsRoot(
                final String container, final List<String> command, final Duration limit) {
            final CommandResult answer = commands.askAsRoot(container, command, limit);
            if (ForwarderSockets.asked(command)) {
                return new CommandResult(answer.command(), 0, ForwarderSockets.LISTENING, "");
            }
            return ForwarderSockets.started(command)
                    ? new CommandResult(answer.command(), there ? 0 : 1, "", "")
                    : answer;
        }

        @Override
        public int asRootDetached(
                final String container, final List<String> command, final Duration limit) {
            final int exit = commands.asRootDetached(container, command, limit);
            return ForwarderSockets.started(command) ? there ? 0 : 1 : exit;
        }

        @Override
        public int asRootDetached(final String container, final List<String> command) {
            final int exit = commands.asRootDetached(container, command);
            return ForwarderSockets.started(command) ? there ? 0 : 1 : exit;
        }

        @Override
        public org.fuin.porelo.runtime.container.CommandOutcome execute(
                final String container,
                final Map<String, String> environment,
                final List<String> command,
                final Path output,
                final Duration timeout,
                final @Nullable RunClient client) {
            return commands.execute(container, environment, command, output, timeout, client);
        }

        @Override
        public PinnedBinary.Answer pinnedBinary(final String container, final String name) {
            return commands.pinnedBinary(container, name);
        }
    }

    /**
     * The runtime's host on a machine where podman connects a container with pasta, as every
     * supported one does: what the test's runner answers itself wins, so a test names another
     * machine there.
     *
     * @param host The runtime's own host.
     */
    private record OnPasta(RuntimeHost host) implements RuntimeHost {

        @Override
        public void startNamespace() {
            host.startNamespace();
        }

        @Override
        public Optional<StalePause> stalePause() {
            return host.stalePause();
        }

        @Override
        public Optional<String> hostAddress(final String image) {
            return host.hostAddress(image)
                    .or(() -> Optional.of(ContainerDescription.HOST_LOOPBACK));
        }

        @Override
        public Optional<String> rootlessNetwork() {
            return host.rootlessNetwork().or(() -> Optional.of(LoopbackMapping.PASTA));
        }

        @Override
        public Optional<java.nio.file.Path> layers() {
            return host.layers();
        }

        @Override
        public Optional<java.nio.file.Path> running() {
            return host.running();
        }

        @Override
        public List<String> commandLine(final List<String> arguments) {
            return host.commandLine(arguments);
        }
    }

    /**
     * A runtime's containers, each made from an image as every container is, which a resume asks
     * with: what the test's runner answers itself wins. Everything else is the runtime's own.
     *
     * @param containers The runtime's own containers.
     * @param ended Whether every run has ended: no container has a run's mark, and every mark asked
     *     about is over.
     */
    private record Made(TaskContainers containers, boolean ended) implements TaskContainers {

        @Override
        public List<ContainerSummary> poreloTasks() {
            return containers.poreloTasks();
        }

        @Override
        public List<ContainerSummary> poreloTasksSoon() {
            return containers.poreloTasksSoon();
        }

        @Override
        public List<ContainerSummary> taskCandidates() {
            return containers.taskCandidates();
        }

        @Override
        public List<String> poreloContainers() {
            return containers.poreloContainers();
        }

        @Override
        public List<IdentityState> containerStates() {
            return containers.containerStates();
        }

        @Override
        public ContainerState stateOf(final String id) {
            return containers.stateOf(id);
        }

        @Override
        public Optional<String> idOf(final String container) {
            return containers.idOf(container);
        }

        @Override
        public Optional<String[]> imageOf(final String container) {
            return containers
                    .imageOf(container)
                    .or(() -> Optional.of(new String[] {"porelo-test", "sha256:test"}));
        }

        @Override
        public Map<String, String> loginContainers(final String label) {
            return containers.loginContainers(label);
        }

        @Override
        public String create(final ContainerDescription description) {
            return containers.create(description);
        }

        @Override
        public void start(final String container) {
            containers.start(container);
        }

        @Override
        public boolean stop(final String container) {
            return containers.stop(container);
        }

        @Override
        public @Nullable String remove(final String container) {
            return containers.remove(container);
        }

        @Override
        public @Nullable String forceRemove(final String container) {
            return containers.forceRemove(container);
        }

        @Override
        public Optional<RunMark> markOf(final String container) {
            return ended ? Optional.empty() : containers.markOf(container);
        }

        @Override
        public RunAnswer ask(final RunMark mark) {
            return ended ? RunAnswer.ENDED : containers.ask(mark);
        }
    }

    /**
     * A runtime's facts without the guarantees given.
     *
     * @param facts The runtime's own facts.
     * @param lacking The guarantees left out.
     */
    private record Lacking(RuntimeFacts facts, Set<Guarantee> lacking) implements RuntimeFacts {

        @Override
        public String kind() {
            return facts.kind();
        }

        @Override
        public String version() {
            return facts.version();
        }

        @Override
        public Set<Guarantee> guarantees() {
            final Set<Guarantee> kept = EnumSet.noneOf(Guarantee.class);
            kept.addAll(facts.guarantees());
            kept.removeAll(lacking);
            return Set.copyOf(kept);
        }

        @Override
        public boolean selinuxLabels() {
            return facts.selinuxLabels();
        }

        @Override
        public boolean sharesFolders(final TaskRuntime runtime) {
            return facts.sharesFolders(runtime);
        }

        @Override
        public Optional<String> unsupported() {
            return facts.unsupported();
        }
    }
}
