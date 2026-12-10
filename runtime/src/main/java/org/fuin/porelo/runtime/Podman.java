package org.fuin.porelo.runtime;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.runtime.container.ContainerState;
import org.fuin.porelo.runtime.container.IdentityState;
import org.fuin.porelo.runtime.container.RunClient;
import org.jspecify.annotations.Nullable;

/**
 * The subset of podman Porelo drives.
 *
 * <p>The command line is used rather than the REST API. It is the interface podman documents for
 * humans and keeps working across versions, it needs no socket to be running, and it behaves the
 * same rootless as rooted. The cost is parsing output, which is why every query asks for an
 * explicit format instead of scraping the default table.
 */
public class Podman implements PodmanProcesses {

    private final CommandRunner runner;

    private final String executable;

    private final @Nullable Path networkConfiguration;

    /**
     * The system property that names the program {@link #execute} starts, for a test.
     *
     * <p>Every other command goes through the runner, which a test fakes. This one starts its
     * process itself, so a unit test reached the developer's real podman, and failed where there is
     * none, as in a Porelo task. A test names a stand-in instead.
     */
    public static final String NAMED = "porelo.podman";

    /**
     * What every start in a task is given last, so no shell it runs through reads a file the task
     * wrote: a non-interactive bash reads the file {@code BASH_ENV} names and an interactive sh the
     * one {@code ENV} names, and both read nothing when the name is empty.
     */
    public static final List<String> NO_START_FILES =
            List.of("--env", "BASH_ENV=", "--env", "ENV=");

    /** The agent's user in a task's container: what every exec runs as unless it is Porelo's. */
    public static final String AGENT_USER = "agent";

    /** The container's root: Porelo's own execs, among them every tmux call. */
    public static final String ROOT_USER = "root";

    /**
     * Returns the start of every exec in a task's container, its user always named.
     *
     * <p><strong>The only place an exec is spelled.</strong> A task's container is created as root,
     * so an exec that named no user would run as root, with the two capabilities the container adds
     * back. A test reads this source and fails on any other exec.
     *
     * @param user {@link #AGENT_USER} or {@link #ROOT_USER}.
     * @param rest What follows: options, the container and the command.
     * @return The arguments, without the executable.
     */
    static List<String> exec(String user, String... rest) {
        final List<String> arguments = new ArrayList<>(List.of("exec", "--user", user));
        arguments.addAll(List.of(rest));
        return arguments;
    }

    /**
     * Constructor using the {@code podman} on the path.
     *
     * @param runner Runs the commands.
     */
    public Podman(CommandRunner runner) {
        this(runner, "podman");
    }

    /**
     * Constructor with an explicit executable.
     *
     * @param runner Runs the commands.
     * @param executable Program name or path.
     */
    public Podman(CommandRunner runner, String executable) {
        this(runner, executable, null);
    }

    /**
     * Constructor with the network configuration Porelo's own containers are started with.
     *
     * @param runner Runs the commands.
     * @param executable Program name or path.
     * @param networkConfiguration File {@link LoopbackMapping} is written to, or {@code null} to
     *     start containers with podman's configuration untouched.
     */
    public Podman(CommandRunner runner, String executable, @Nullable Path networkConfiguration) {
        this(runner, executable, networkConfiguration, System::getenv);
    }

    /**
     * Constructor with the environment to read the operator's terminal from.
     *
     * @param runner Runs the commands.
     * @param executable Program name or path.
     * @param networkConfiguration File {@link LoopbackMapping} is written to, or {@code null}.
     * @param environment Reads an environment variable, for a test that has its own.
     */
    public Podman(
            CommandRunner runner,
            String executable,
            @Nullable Path networkConfiguration,
            java.util.function.UnaryOperator<String> environment) {
        this(
                new PodmanSettings(
                        runner,
                        executable,
                        networkConfiguration,
                        environment,
                        null,
                        null,
                        () -> org.fuin.porelo.wire.LimitFactors.DEFAULT));
    }

    /**
     * Constructor with the settings every class that acts for this runtime shares.
     *
     * @param settings The settings.
     */
    Podman(final PodmanSettings settings) {
        this.settings = settings;
        this.limits = settings.limits();
        this.runner = settings.runner();
        this.executable = settings.executable();
        this.networkConfiguration = settings.networkConfiguration();
        this.taskProfile = settings.taskProfile();
    }

    /** What this runtime is made with, shared by every class that acts for it. */
    private final PodmanSettings settings;

    /**
     * Returns the task containers as this runtime lists them, built from its own settings.
     *
     * @return The task containers.
     */
    public org.fuin.porelo.runtime.container.TaskContainers containers() {
        return new PodmanContainers(settings);
    }

    /**
     * Returns the commands run in a task's container, built from this runtime's settings.
     *
     * @return The commands.
     */
    public org.fuin.porelo.runtime.container.TaskCommands commands() {
        return new PodmanCommands(settings);
    }

    /**
     * Returns the files of a task's container, built from this runtime's settings.
     *
     * @return The files.
     */
    public org.fuin.porelo.runtime.container.TaskFiles files() {
        return new PodmanFiles(settings);
    }

    /**
     * Returns the agent's sessions, built from this runtime's settings.
     *
     * @return The sessions.
     */
    public org.fuin.porelo.runtime.container.TaskSessions sessions() {
        return new PodmanSessions(settings);
    }

    /**
     * Returns a task's images, built from this runtime's settings.
     *
     * @return The images.
     */
    public org.fuin.porelo.runtime.container.TaskImages images() {
        return new PodmanImages(settings);
    }

    /**
     * Returns what this runtime is and gives.
     *
     * @return The facts.
     */
    public org.fuin.porelo.runtime.container.RuntimeFacts facts() {
        return new PodmanFacts(settings);
    }

    /**
     * The factors this runtime's own time limits, and a task image's, follow; asked for only when a
     * limit is used, so a runtime made for something else never reads the account's settings.
     */
    private final java.util.function.Supplier<org.fuin.porelo.wire.LimitFactors> limits;

    /** How long a container asked to stop has before podman kills it. */
    static final java.time.Duration STOP_GRACE = java.time.Duration.ofSeconds(5);

    /**
     * Returns this runtime with its time limits, and those a task image is built with, under the
     * account's factors.
     *
     * @param factors The factors.
     * @return The runtime.
     */
    public Podman limitedBy(final org.fuin.porelo.wire.LimitFactors factors) {
        return limitedBy(() -> factors);
    }

    /**
     * Returns this runtime with its time limits under factors asked for when a limit is used.
     *
     * @param factors Gives the factors.
     * @return The runtime.
     */
    public Podman limitedBy(
            final java.util.function.Supplier<org.fuin.porelo.wire.LimitFactors> factors) {
        return new Podman(settings.withLimits(factors));
    }

    /**
     * Returns how long a container asked to stop has before podman kills it, in the whole seconds
     * {@code podman stop --time} takes, rounded up.
     *
     * @param limits The factors.
     * @return {@link #STOP_GRACE} under {@code machines}.
     */
    static long stopGrace(final org.fuin.porelo.wire.LimitFactors limits) {
        return (limits.machines(STOP_GRACE).toMillis() + 999) / 1000;
    }

    /**
     * Returns this runtime acting only on the tasks Porelo recorded, each by the container id it
     * recorded.
     *
     * <p><strong>A task is what Porelo made, never what is named like one</strong> (2026-10-04):
     * anything that runs as the account can start a container with any name and any label. So a
     * task is listed only when its live id is the one Porelo recorded when it created it, and every
     * act on a task - start, stop, remove, exec, its screen, a line typed into it - goes to that
     * id, never to the name. A name with no record is acted on by nothing.
     *
     * @param records Each task's name to the id recorded for it, or {@code null} for none.
     * @return The runtime that checks.
     */
    public Podman recognizing(java.util.function.Function<String, @Nullable String> records) {
        return new Podman(settings.withRecorded(records));
    }

    /**
     * The AppArmor profile an agent's start is put into, or {@code null} to start it as it comes.
     */
    private final @Nullable String taskProfile;

    /**
     * Returns this runtime putting every start of the agent, or of what the agent controls, into an
     * AppArmor profile: the agent's unattended run, an attached shell and the task's session, whose
     * tmux server runs the agent. Porelo's own short execs - {@code infocmp}, {@code tee}, {@code
     * mkdir}, {@code chmod}, what runs as root - stay as they are.
     *
     * <p>Pass {@code AppArmorProfile.taskProfile()}: only a process wearing plain {@code porelo}
     * can serve the wrapped task's sockets. A stack such as {@code porelo//&unconfined} yields
     * {@code null}, leaving every start as it was.
     *
     * @param profile The profile, or {@code null} for none.
     * @return The runtime that puts the agent there.
     */
    public Podman confining(@Nullable String profile) {
        return new Podman(settings.withTaskProfile(profile));
    }

    /**
     * Returns a start of the agent as it is to be run in the container.
     *
     * @param command Program and arguments.
     * @return The command, through {@link PodmanSessions#ENTER} where a task profile holds.
     */
    private List<String> entering(List<String> command) {
        return PodmanSessions.entering(taskProfile, command);
    }

    /**
     * Returns what to hand podman for a container: for a task, the id Porelo recorded for it.
     *
     * @param container A container name.
     * @return The id recorded for a task; the name itself for anything else, or where nothing is
     *     recorded at all.
     * @throws NotATaskException For a task name Porelo has no record of.
     */
    String target(String container) {
        return settings.target(container);
    }

    private Command podman(String... arguments) {
        return settings.podman(arguments);
    }

    private Command podman(List<String> arguments) {
        return podman(arguments.toArray(String[]::new));
    }

    /**
     * Says how a podman call failed: its exit code and the first line it wrote to standard error.
     *
     * <p>That line is the one an operator can act on; a report that says only "failed" drops it.
     *
     * @param result The failed call.
     * @return For example {@code exit 125: Error: cannot set up namespace}.
     */
    private static String failure(CommandResult result) {
        final String first =
                result.standardError()
                        .lines()
                        .map(String::strip)
                        .filter(line -> !line.isEmpty())
                        .findFirst()
                        .orElse("");
        if (first.isEmpty()) {
            return "exit " + result.exitCode() + ", nothing on standard error";
        }
        return "exit "
                + result.exitCode()
                + ": "
                + (first.length() > 200 ? first.substring(0, 200) + "..." : first);
    }

    /**
     * Makes a call that lists and changes nothing in a scope of its own, where this machine can
     * give it one. A process's first podman call after a boot starts podman's pause process, which
     * stays in its starter's control group until that call ends; ended with that group, it leaves
     * every later call failing (see {@link StalePause}). Made before any other call of the process,
     * so none runs beside it.
     *
     * @throws CommandException If it fails, whether the scope or podman did.
     */
    public void startNamespace() {
        startNamespace(
                command ->
                        org.fuin.porelo.core.process.Scope.around(
                                "porelo podman namespace", command));
    }

    void startNamespace(final java.util.function.UnaryOperator<List<String>> scope) {
        listing(Command.of(scope.apply(podman("ps", "--quiet").arguments())));
    }

    /**
     * Asks podman for a listing and tells whether it fails because its pause process is gone.
     *
     * @return The file that names it, or empty for any other answer.
     */
    public Optional<StalePause> stalePause() {
        try {
            return stalePause(runner.run(podman("ps", "--quiet")));
        } catch (CommandException ex) {
            return Optional.empty();
        }
    }

    private Optional<StalePause> stalePause(final CommandResult result) {
        return settings.stalePause(result);
    }

    private CommandResult listing(final Command command) {
        return settings.listing(command);
    }

    /** Oldest podman Porelo runs on. */
    public static final int MINIMUM_MAJOR = 5;

    /**
     * Returns the podman version.
     *
     * @return Version string such as {@code 5.7.0}.
     */
    public String version() {
        return runner.runOrFail(podman("version", "--format", "{{.Client.Version}}"))
                .trimmedOutput();
    }

    /**
     * Tells whether this podman is one Porelo supports.
     *
     * <p>podman 4 is refused rather than run with less than the guarantees Porelo describes. It has
     * no pasta, so the host's loopback cannot be mapped into a container and the git gate has to
     * bind every interface - the endpoint a task pushes to then sits on the operator's network,
     * held shut by the per-task token alone. Carrying two networking paths, only one of which keeps
     * the property the documentation states, is worse than naming the version this needs. Ubuntu
     * 24.04 LTS ships 4.9.3, so this is a real refusal and not a theoretical one.
     *
     * @return Empty when the version is supported, otherwise what to say about it.
     */
    public Optional<String> unsupportedVersion() {
        final CommandResult result =
                runner.run(podman("version", "--format", "{{.Client.Version}}"));
        if (!result.successful()) {
            return Optional.of(
                    "podman fails 'podman version' ("
                            + failure(result)
                            + "); Porelo needs podman "
                            + MINIMUM_MAJOR
                            + " or newer");
        }
        final String reported = result.trimmedOutput();
        final int dot = reported.indexOf('.');
        try {
            if (Integer.parseInt(dot < 0 ? reported : reported.substring(0, dot))
                    >= MINIMUM_MAJOR) {
                return Optional.empty();
            }
        } catch (NumberFormatException ex) {
            // A version that cannot be read is not a version that can be trusted to be new enough,
            // and saying which one was found is what makes that reviewable.
            return Optional.of(
                    "podman reports '"
                            + reported
                            + "', which is not a version Porelo"
                            + " can read; it needs podman "
                            + MINIMUM_MAJOR
                            + " or newer");
        }
        return Optional.of(
                "podman "
                        + reported
                        + " is too old; Porelo needs podman "
                        + MINIMUM_MAJOR
                        + " or newer, because older ones cannot map this host's loopback"
                        + " into a container and the git gate would sit on your local network");
    }

    /**
     * Returns the address a container reaches this host at.
     *
     * <p>Asked rather than assumed, because podman decides it and the answer differs by version:
     * measured on 2026-09-05, podman 5.8.1 gives {@code 169.254.1.2} and podman 4.9.3 gives the
     * host's own LAN address. Ubuntu 24.04 LTS ships 4.9.3, so a hardcoded constant firewalled the
     * git gate off for everyone on that release, with a push that hung until it timed out as the
     * only symptom.
     *
     * <p>It has to be a throwaway container rather than a query: the name is written into a
     * container's {@code /etc/hosts}, and podman fills that in only once the container starts -
     * after {@code create} there is not even a file. The image is one the caller already needs, so
     * nothing extra is pulled; one that is not there is loaded first, within its limit.
     *
     * @param image Image to ask with.
     * @return The address, or empty when it cannot be determined.
     */
    public Optional<String> hostAddressFromContainer(String image) {
        new PodmanImages(settings).load(image);
        final CommandResult result = runner.run(podman("run", "--rm", image, "cat", "/etc/hosts"));
        if (!result.successful()) {
            return Optional.empty();
        }
        for (final String line : result.trimmedOutput().split("\n")) {
            final String entry = line.strip();
            if (entry.isEmpty() || entry.startsWith("#")) {
                continue;
            }
            final String[] fields = entry.split("\\s+");
            for (int i = 1; i < fields.length; i++) {
                if (ContainerDescription.HOST_FROM_CONTAINER.equals(fields[i])) {
                    return Optional.of(fields[0]);
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Creates a container without starting it.
     *
     * @param specification What to create.
     * @return Container id.
     */
    public String create(ContainerDescription specification) {
        return containers().create(specification);
    }

    /**
     * Starts a created container, with Porelo's own network configuration.
     *
     * @param container Container name or id.
     */
    public void start(String container) {
        containers().start(container);
    }

    /**
     * Returns how podman connects a rootless container to the network.
     *
     * <p>Asked rather than assumed, because it decides whether the git gate can bind loopback only:
     * {@link LoopbackMapping} is a pasta option, and podman ignores it under slirp4netns without
     * saying so.
     *
     * @return {@code pasta} or {@code slirp4netns}, or empty when podman cannot be asked.
     */
    public Optional<String> rootlessNetworkCmd() {
        final CommandResult result =
                runner.run(podman("info", "--format", "{{.Host.RootlessNetworkCmd}}"));
        if (!result.successful() || result.trimmedOutput().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(result.trimmedOutput());
    }

    /**
     * Returns how many paths the container has that its image does not.
     *
     * <p>What an agent installs inside a container - packages, a toolchain, a cache it warmed - is
     * destroyed with the container and has nowhere to arrive, unlike the workspace, which the gate
     * holds. Nothing else records it, so removal is the last moment it can be counted.
     *
     * <p>Added paths only. {@code podman diff} also reports a directory as changed the moment
     * anything under it moves, which is true of {@code /etc} and {@code /var} on any container that
     * ran at all, and counting those would put a number in front of an operator that is never zero
     * and therefore means nothing.
     *
     * @param container Container name or id.
     * @return How many paths were added, or zero when podman cannot say.
     */
    public long addedPaths(String container) {
        final CommandResult result = runner.run(podman("diff", target(container)));
        if (!result.successful()) {
            // Not an error: this is a nicety on the way to removing something, and a container that
            // is already gone answers nothing.
            return 0;
        }
        return result.standardOutput().lines().filter(line -> line.startsWith("A ")).count();
    }

    /**
     * Returns the id of a container, if it exists.
     *
     * @param container Container name.
     * @return Container id, or empty.
     */
    public Optional<String> idOf(String container) {
        return containers().idOf(container);
    }

    /**
     * Inspects the captured container id directly, independently of its current name.
     *
     * @param id The recorded container id.
     * @return Absence or a terminal state only when positively confirmed.
     */
    public ContainerState stateOf(String id) {
        return containers().stateOf(id);
    }

    /**
     * Lists all identities in runtime order, failing if the inventory cannot be read.
     *
     * @return Full ids and states from one query.
     */
    public List<IdentityState> containerStates() {
        return containers().containerStates();
    }

    /**
     * Returns the host process id of a running container's init process.
     *
     * @param container Container name or id.
     * @return Process id, or empty if the container is not running.
     */
    @Override
    public Optional<Long> pidOf(String container) {
        final CommandResult result =
                runner.run(
                        podman(
                                "container",
                                "inspect",
                                "--format",
                                "{{.State.Pid}}",
                                target(container)));
        if (!result.successful()) {
            return Optional.empty();
        }
        try {
            final long pid = Long.parseLong(result.trimmedOutput());
            return pid > 0 ? Optional.of(pid) : Optional.empty();
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    /**
     * Lists the processes running in a container, each by the words of its command line, as the
     * host's process table shows them: nothing runs inside the container, whose image carries no
     * {@code ps}.
     *
     * @param container Container name or id.
     * @return The words of each process, or empty when the runtime did not say: a container that is
     *     not running, or an answer that is not the table asked for.
     */
    @Override
    public Optional<List<List<String>>> processes(String container) {
        final CommandResult result;
        try {
            result = runner.run(podman("top", target(container), "args"));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
        if (!result.successful()) {
            return Optional.empty();
        }
        final List<String> lines = result.standardOutput().lines().toList();
        // The table's heading is how an answer is told from one that is no table at all.
        if (lines.isEmpty() || !lines.getFirst().strip().equals("COMMAND")) {
            return Optional.empty();
        }
        final List<List<String>> processes = new ArrayList<>();
        for (final String line : lines.subList(1, lines.size())) {
            if (!line.isBlank()) {
                processes.add(List.of(line.strip().split("\\s+")));
            }
        }
        return Optional.of(List.copyOf(processes));
    }

    /**
     * Stops a container without removing it.
     *
     * @param container Container name or id.
     * @return Whether podman said it stopped.
     */
    public boolean stop(String container) {
        return containers().stop(container);
    }

    /**
     * Stops a container, then removes it.
     *
     * @param container Container name or id.
     * @return Why the runtime refused the removal, or {@code null}.
     */
    public @Nullable String remove(String container) {
        return containers().remove(container);
    }

    /**
     * Removes a container, running or not, without stopping it first.
     *
     * @param container Container name or id.
     * @return Why the runtime refused, or {@code null}.
     */
    public @Nullable String forceRemove(String container) {
        return containers().forceRemove(container);
    }

    /**
     * Lists the names of all containers Porelo created.
     *
     * @return Container names, running or not.
     */
    public List<String> poreloContainers() {
        return containers().poreloContainers();
    }

    /**
     * Lists the login containers on this machine, running or not, each with the value of one label.
     *
     * @param label The label naming whose login it is.
     * @return Each login container's name with that label's value, "" where it carries none.
     */
    public java.util.Map<String, String> loginContainers(final String label) {
        return containers().loginContainers(label);
    }

    /**
     * Runs a short command in a container and returns what it printed.
     *
     * <p>For the small questions - what does the workspace look like, what is this variable set to
     * - where the answer is the point and it fits in memory. {@link #execute} is for an agent run,
     * whose output is measured in megabytes and belongs in a file.
     *
     * <p><strong>Execs as the container's agent user, never as its root.</strong> Porelo runs git
     * in the workspace the agent writes through this and {@link #execute}, so a hook, filter,
     * fsmonitor, {@code sshCommand}, credential helper or {@code insteadOf} the agent planted runs
     * with only the rights the agent already has: no capabilities, no new privileges. No exec as
     * the root runs git.
     *
     * @param container Container name or id.
     * @param environment Extra variables for this command only.
     * @param command Program and arguments.
     * @return The result, successful or not.
     */
    public CommandResult ask(
            String container, Map<String, String> environment, List<String> command) {
        final List<String> arguments = exec(AGENT_USER);
        arguments.addAll(PodmanArguments.passedThrough(environment.keySet()));
        arguments.add(target(container));
        arguments.addAll(command);
        return runner.run(podman(arguments.toArray(new String[0])).withEnvironment(environment));
    }

    /**
     * Checks, as the container's root, the program the task's image pinned for a name.
     *
     * @param container Container name or id.
     * @param name The program's bare name, as the image recorded it.
     * @return Its checked path, or why it must not be started; a check that could not run is not an
     *     answer of yes.
     */
    public PinnedBinary.Answer pinnedBinary(String container, String name) {
        if (!PinnedBinary.pinnable(name)) {
            return new PinnedBinary.Unpinned(PinnedBinary.Reason.UNRECORDED, name);
        }
        try {
            return PinnedBinary.read(
                    name,
                    runner.run(
                            podman(
                                    exec(
                                            ROOT_USER,
                                            target(container),
                                            "/bin/sh",
                                            "-c",
                                            PinnedBinary.CHECK,
                                            PinnedBinary.CHECKED_BY,
                                            name))));
        } catch (RuntimeException ex) {
            return new PinnedBinary.Unpinned(PinnedBinary.Reason.UNCHECKED, "");
        }
    }

    /**
     * Lists Porelo's containers with the state the runtime reports for each.
     *
     * @return Summaries, running or not, in the runtime's own order.
     */
    public List<ContainerSummary> poreloTasks() {
        return containers().poreloTasks();
    }

    /**
     * Lists the containers shaped like a task, including ones whose recorded id no longer matches.
     *
     * @return Summaries, running or not, in the runtime's own order.
     */
    public List<ContainerSummary> taskCandidates() {
        return containers().taskCandidates();
    }

    /**
     * Runs a command inside a running container and writes its output to a file.
     *
     * <p>Output goes to a file rather than being collected in memory: an agent run produces a great
     * deal of it, and the file is also what the agent's own formatter is later asked to render.
     *
     * @param container Container name or id.
     * @param environment Extra variables for this command only.
     * @param command Program and arguments.
     * @param output File to write standard output and error into.
     * @param timeout How long the command may run.
     * @return Exit code of the command.
     * @throws ContainerException If the command cannot be started.
     */
    /**
     * Returns the argument list an unattended run is started with.
     *
     * <p>Separate so it can be read without starting anything, which is the only way to assert what
     * it does NOT contain.
     *
     * @param container Container name or id.
     * @param environment Extra variables for this command only.
     * @param command Program and arguments.
     * @return Arguments.
     */
    List<String> executeArguments(
            String container, Map<String, String> environment, List<String> command) {
        final List<String> arguments = new ArrayList<>(List.of(executable));
        arguments.addAll(exec(AGENT_USER));
        arguments.addAll(PodmanArguments.passedThrough(environment.keySet()));
        arguments.addAll(NO_START_FILES);
        arguments.add(target(container));
        arguments.addAll(entering(command));
        return List.copyOf(arguments);
    }

    public int execute(
            String container,
            Map<String, String> environment,
            List<String> command,
            Path output,
            Duration timeout) {
        return execute(container, environment, command, output, timeout, null);
    }

    /**
     * Writes the exit code of the command it is given to the file it is named after, whole, and
     * ends with that code. It writes nothing beside it: its output is the run's log.
     */
    private static final String KEEPING_EXIT =
            "\"$@\"; code=$?;"
                    + " { printf '%s\\n' \"$code\" >\"$0.new\" && mv -f \"$0.new\" \"$0\"; } 2>/dev/null;"
                    + " exit \"$code\"";

    /** A name the shell hands on to what it starts; it drops a variable of any other name. */
    private static final java.util.regex.Pattern SHELL_NAME =
            java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    /**
     * Returns what starts a run's client: in a scope of its own, so that its starter's end does not
     * end it, and through a shell that keeps its exit code.
     *
     * @param container The task, which the scope is named after.
     * @param environment The run's variables; one the shell would drop has the client started
     *     without it, and its exit code is then not kept.
     * @param client What the client leaves.
     * @param arguments The client's own command.
     * @return The command.
     */
    static List<String> clientArguments(
            String container,
            Map<String, String> environment,
            RunClient client,
            List<String> arguments) {
        final List<String> kept = new ArrayList<>();
        if (environment.keySet().stream().allMatch(SHELL_NAME.asMatchPredicate())) {
            kept.addAll(List.of("/bin/sh", "-c", KEEPING_EXIT, client.exit().toString()));
        }
        kept.addAll(arguments);
        return org.fuin.porelo.core.process.Scope.around("porelo " + container + " run", kept);
    }

    /**
     * Runs a command inside a running container as {@link #execute(String, Map, List, Path,
     * Duration)} does, with a client that goes on when the process waiting for it ends.
     *
     * @param container Container name or id.
     * @param environment Extra variables for this command only.
     * @param command Program and arguments.
     * @param output File to write standard output and error into.
     * @param timeout How long the command may run.
     * @param client What the client leaves, or {@code null} for one that is its starter's alone.
     * @return Exit code of the command.
     * @throws ContainerException If the command cannot be started.
     */
    public int execute(
            String container,
            Map<String, String> environment,
            List<String> command,
            Path output,
            Duration timeout,
            @Nullable RunClient client) {

        // NO --interactive, and that is load-bearing rather than an omission. Measured on
        // 2026-09-12: two shipped agents block at startup when stdin is an open pipe - one sat in
        // 'readPipedInput' past 150 s, pi produced nothing for 180 s - and both run normally with
        // stdin closed. Without '-i' podman attaches nothing to the container's stdin, so the agent
        // sees it closed. Adding the flag here would hang an unattended run forever, and it would
        // look like a task that is WORKING, because the agent's own "still starting" lines keep the
        // log growing. A test asserts this flag stays absent.
        final List<String> arguments =
                new ArrayList<>(executeArguments(container, environment, command));
        final String named = System.getProperty(NAMED);
        if (named != null && !named.isBlank()) {
            arguments.set(0, named);
        }

        try {
            final ProcessBuilder builder =
                    new ProcessBuilder(
                                    client == null
                                            ? arguments
                                            : clientArguments(
                                                    container, environment, client, arguments))
                            .redirectErrorStream(true)
                            .redirectOutput(output.toFile());
            // Where the values go, since the arguments above carry only the names.
            builder.environment().putAll(environment);
            final Process process = builder.start();
            if (client != null) {
                client.started().accept(process.toHandle());
            }
            if (!process.waitFor(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)) {
                // Only the client: the agent in the container goes on until the caller stops it.
                // The shell goes first, so it keeps no exit code of a client ended here; what it
                // started would go on without it.
                final List<ProcessHandle> started = process.children().toList();
                process.destroyForcibly();
                started.forEach(ProcessHandle::destroyForcibly);
                throw new RunTimedOut(timeout);
            }
            return process.exitValue();
        } catch (IOException ex) {
            throw new ContainerException("Cannot run the agent in " + container, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ContainerException("Interrupted while running the agent", ex);
        }
    }

    /**
     * Returns the arguments that write a file inside a container, reading it from standard input.
     *
     * <p>Over standard input rather than as an argument: one of these files carries the task's
     * token, and a command line is readable by every process on the host.
     *
     * @param container Container name.
     * @param path Absolute path inside the container.
     * @return Arguments.
     */
    public List<String> writeFileArguments(String container, String path) {
        // 'tee', so the path is an ARGUMENT rather than text in a script. This was one 'sh -c' with
        // the path concatenated into single quotes three times over, and a path containing a quote
        // ended the quoting and turned the rest into commands - executed in the container as the
        // agent user. The path comes from the agent's own answer, which makes that a command
        // injection across an API boundary rather than a formatting slip.
        //
        // Nothing here needs a shell: the content arrives on standard input and tee writes it,
        // which is the whole of what the removed script did apart from mkdir and chmod - and those
        // are their own calls now, for the same reason.
        final List<String> arguments = new ArrayList<>(List.of(executable));
        arguments.addAll(exec(AGENT_USER, "--interactive", target(container), "tee", path));
        return List.copyOf(arguments);
    }

    /**
     * Returns the arguments that run a command as root in a task's container: what Porelo does with
     * the files it hands to a task, which the agent may read but not change.
     *
     * <p>The command and its arguments stay separate, never one string for a shell: a file name a
     * person chose must only ever be a path.
     *
     * @param container Container name.
     * @param command The command and its arguments.
     * @return Arguments.
     */
    public List<String> asRootArguments(String container, List<String> command) {
        final List<String> arguments = new java.util.ArrayList<>(List.of(executable));
        arguments.addAll(exec(ROOT_USER, target(container)));
        arguments.addAll(command);
        return arguments;
    }

    /**
     * Returns the arguments that start a command as root in a task's container and return at once,
     * the command going on in the container: a writer that lives as long as the container does.
     *
     * @param container Container name.
     * @param command The command and its arguments.
     * @return Arguments.
     */
    public List<String> asRootDetachedArguments(String container, List<String> command) {
        return asUserDetachedArguments(container, "root", command);
    }

    /**
     * Returns the arguments that start a command as a given user in a task's container and return
     * at once.
     *
     * @param container Container name.
     * @param user The user in the container.
     * @param command The command and its arguments.
     * @return Arguments.
     */
    public List<String> asUserDetachedArguments(
            String container, String user, List<String> command) {
        final List<String> arguments = new java.util.ArrayList<>(List.of(executable));
        arguments.addAll(exec(user, "--detach", target(container)));
        arguments.addAll(command);
        return arguments;
    }

    /**
     * Returns the arguments that run a command as root in a task's container, reading standard
     * input.
     *
     * @param container Container name.
     * @param command The command and its arguments.
     * @return Arguments.
     */
    public List<String> asRootWithInputArguments(String container, List<String> command) {
        final List<String> arguments = new java.util.ArrayList<>(List.of(executable));
        arguments.addAll(exec(ROOT_USER, "--interactive", target(container)));
        arguments.addAll(command);
        return arguments;
    }

    /**
     * Returns the arguments that create the directory a file is about to be written into.
     *
     * @param container Container name.
     * @param path Absolute path of the file itself.
     * @return Arguments.
     */
    public List<String> makeParentArguments(String container, String path) {
        final List<String> arguments = new ArrayList<>(List.of(executable));
        arguments.addAll(
                exec(
                        AGENT_USER,
                        target(container),
                        "mkdir",
                        "-p",
                        path.substring(0, path.lastIndexOf('/'))));
        return List.copyOf(arguments);
    }

    /**
     * Returns the arguments that set a written file's permissions.
     *
     * @param container Container name.
     * @param path Absolute path inside the container.
     * @param mode Octal permissions.
     * @return Arguments.
     */
    public List<String> setModeArguments(String container, String path, String mode) {
        final List<String> arguments = new ArrayList<>(List.of(executable));
        arguments.addAll(exec(AGENT_USER, target(container), "chmod", mode, path));
        return List.copyOf(arguments);
    }

    /**
     * Returns an argument list for the runtime, for a caller that runs it on this terminal.
     *
     * <p>Exists because an interactive login has to reach the person's own terminal: a command
     * whose output this collected would show them nothing, and a login that prints a URL nobody
     * sees is a login that never finishes.
     *
     * @param arguments What to pass to the runtime.
     * @return The executable followed by those arguments.
     */
    public List<String> arguments(List<String> arguments) {
        final List<String> all = new ArrayList<>();
        all.add(executable);
        all.addAll(arguments);
        return List.copyOf(all);
    }

    /**
     * Copies a path out of a container onto this machine.
     *
     * <p>Used to collect what a login left behind, so the credential is read by the same extractor
     * that reads one from a directory on the node - rather than by a second implementation that
     * would eventually disagree with the first about where an agent keeps things.
     *
     * @param container Container to copy from.
     * @param source Path inside it.
     * @param target Directory on this machine.
     */
    public void copyOut(String container, String source, Path target) {
        runner.runOrFail(podman("cp", target(container) + ":" + source, target.toString()));
    }

    /**
     * Reads one file of a container's workspace as the agent's user, writing at most {@code most}
     * bytes of it to a file on this machine: what a task shows its person.
     *
     * <p>As the agent's user, so it reads nothing the agent could not read itself, and only a
     * regular file reached by no link at all: {@code realpath} of the path must be the path itself.
     * The path is an argument of a fixed script, never text in it.
     *
     * @param container The task's container.
     * @param path An absolute, normalized path under {@code /workspace}.
     * @param most The most bytes to read; one more than a bound tells a larger file apart.
     * @param target The file on this machine its bytes are written to.
     * @return 0 when read; {@link #READ_MISSING}, {@link #READ_LINKED} or {@link #READ_NOT_A_FILE}
     *     when refused; anything else when it could not run.
     */
    public int readFile(String container, String path, long most, Path target) {
        final List<String> arguments = new ArrayList<>(List.of(executable));
        arguments.addAll(readFileArguments(container, path, most));
        final String named = System.getProperty(NAMED);
        if (named != null && !named.isBlank()) {
            arguments.set(0, named);
        }
        try {
            final Process process =
                    new ProcessBuilder(arguments)
                            .redirectOutput(target.toFile())
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .redirectInput(
                                    ProcessBuilder.Redirect.from(new java.io.File("/dev/null")))
                            .start();
            if (!process.waitFor(
                    READ_TIMEOUT.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new RunTimedOut(READ_TIMEOUT);
            }
            return process.exitValue();
        } catch (IOException ex) {
            throw new ContainerException("Cannot read " + path + " in " + container, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ContainerException("Interrupted while reading " + path, ex);
        }
    }

    /** No file at the path. */
    public static final int READ_MISSING = 3;

    /** A link on the way to the file, or the file a link. */
    public static final int READ_LINKED = 4;

    /** Something there, but no regular file. */
    public static final int READ_NOT_A_FILE = 5;

    static final java.time.Duration READ_TIMEOUT = java.time.Duration.ofSeconds(60);

    /**
     * The script {@link #readFile} runs: the path and the count are its arguments, never its text.
     * The file is opened once and what is read is that open file, checked to be a regular file: a
     * file swapped for another kind after the checks by name is never read. Opening a FIFO swapped
     * in between the checks and the open waits for a writer; {@code READ_TIMEOUT} bounds that wait
     * on the host, as no other script here runs under {@code timeout}.
     */
    static final String READ_SCRIPT =
            "p=$1; n=$2; [ -L \"$p\" ] && exit 4; r=$(realpath -e -- \"$p\") || exit 3;"
                    + " [ \"$r\" = \"$p\" ] || exit 4; [ -f \"$p\" ] || exit 5;"
                    + " exec 3< \"$p\" || exit 1; [ -f /proc/self/fd/3 ] || exit 5;"
                    + " exec head -c \"$n\" <&3";

    /**
     * Returns the arguments {@link #readFile} runs podman with, without the executable.
     *
     * @param container The task's container.
     * @param path The path in it.
     * @param most The most bytes.
     * @return Arguments.
     */
    List<String> readFileArguments(String container, String path, long most) {
        final List<String> arguments = exec(AGENT_USER);
        arguments.add(target(container));
        arguments.addAll(List.of("sh", "-c", READ_SCRIPT, "sh", path, Long.toString(most)));
        return arguments;
    }
}
